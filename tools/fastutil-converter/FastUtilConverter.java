import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;
import java.util.jar.*;
import java.util.stream.Collectors;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;

/**
 * Replaces java.util collections with their FastUtil equivalents in compiled classes, only where the
 * replacement cannot be observed. See README.md for the rules.
 *
 * usage: FastUtilConverter &lt;in.jar&gt; &lt;out.jar&gt; &lt;report.txt&gt; &lt;kinds: list,hash,linked,identity&gt; &lt;library jars...&gt;
 */
public final class FastUtilConverter implements Opcodes {
    static final String U = "java/util/", F = "it/unimi/dsi/fastutil/objects/";
    record Target(String kind, String type) {}
    static final Map<String, Target> TARGETS = Map.of(
        U + "ArrayList", new Target("list", F + "ObjectArrayList"),
        U + "HashMap", new Target("hash", F + "Object2ObjectOpenHashMap"),
        U + "HashSet", new Target("hash", F + "ObjectOpenHashSet"),
        U + "LinkedHashMap", new Target("linked", F + "Object2ObjectLinkedOpenHashMap"),
        U + "LinkedHashSet", new Target("linked", F + "ObjectLinkedOpenHashSet"),
        U + "IdentityHashMap", new Target("identity", F + "Reference2ObjectOpenHashMap"));
    static final String G = "com/google/common/collect/";
    /** Guava factories without arguments; they are just `new X()`. */
    static final Map<String, String> FACTORIES = Map.of(
        G + "Lists.newArrayList", U + "ArrayList", G + "Maps.newHashMap", U + "HashMap", G + "Sets.newHashSet", U + "HashSet",
        G + "Maps.newLinkedHashMap", U + "LinkedHashMap", G + "Sets.newLinkedHashSet", U + "LinkedHashSet",
        G + "Maps.newIdentityHashMap", U + "IdentityHashMap");
    static final Set<String> CTORS = Set.of("()V", "(I)V", "(IF)V", "(Ljava/util/Map;)V", "(Ljava/util/Collection;)V");
    /** Methods whose result does not depend on iteration order. */
    static final Set<String> KEYED = Set.of("get", "put", "putIfAbsent", "containsKey", "containsValue", "remove", "size", "isEmpty", "clear",
        "getOrDefault", "computeIfAbsent", "computeIfPresent", "compute", "merge", "replace", "putAll", "add", "contains", "addAll",
        "removeAll", "retainAll", "containsAll", "removeIf", "<init>");
    /** Iteration without entrySet(): FastUtil entries are views of a slot, java.util entries are stable objects. */
    static final Set<String> ITERATION = Set.of("keySet", "values", "forEach", "iterator", "stream");

    /** Follows a value through locals, dup and casts back to the instructions that produced it. */
    static final class Origins extends SourceInterpreter {
        Origins() { super(ASM9); }
        @Override public SourceValue copyOperation(AbstractInsnNode insn, SourceValue v) { return v; }
        @Override public SourceValue unaryOperation(AbstractInsnNode insn, SourceValue v) {
            return insn.getOpcode() == CHECKCAST ? v : super.unaryOperation(insn, v);
        }
    }

    static final class Uses {
        String typeProblem;
        boolean escapes, mixed;
        final Set<String> calls = new TreeSet<>(), fields = new TreeSet<>();
    }
    record Site(ClassNode owner, MethodNode method, AbstractInsnNode insn, String type, Uses uses) {}

    static final Map<String, ClassNode> world = new HashMap<>();
    static final Map<String, List<String>> subclasses = new HashMap<>();
    static final Map<String, Uses> fieldUses = new HashMap<>();
    static final Map<String, FieldNode> fieldNodes = new HashMap<>();

    static ClassNode node(String n) {
        return world.computeIfAbsent(n, k -> {
            try (InputStream in = ClassLoader.getPlatformClassLoader().getResourceAsStream(k + ".class")) {
                if (in == null) return null;
                ClassNode c = new ClassNode();
                new ClassReader(in).accept(c, ClassReader.SKIP_CODE);
                return c;
            } catch (IOException e) { throw new UncheckedIOException(e); }
        });
    }
    static boolean isInterface(String n) { ClassNode c = node(n); return c != null && (c.access & ACC_INTERFACE) != 0; }
    static boolean subtype(String a, String b) {
        for (String s = a; s != null; ) {
            if (s.equals(b)) return true;
            ClassNode c = node(s);
            if (c == null) return false;
            for (String i : c.interfaces) if (subtype(i, b)) return true;
            s = c.superName;
        }
        return false;
    }

    /** Is a replacement for `type` assignable to a slot of type `desc`? */
    static boolean fits(String desc, String type) {
        Type t = Type.getType(desc);
        return t.getSort() == Type.OBJECT && subtype(TARGETS.get(type).type(), t.getInternalName());
    }

    static boolean declaresHash(ClassNode c) { return c.methods.stream().anyMatch(m -> m.name.equals("hashCode") && m.desc.equals("()I")); }
    /** Identity hash keys already iterate in a different order on every run, so no code can rely on it. */
    static boolean identityHashed(String key) {
        if (key.equals("java/lang/Class")) return true;
        ClassNode c = node(key);
        if (c == null || (c.access & ACC_INTERFACE) != 0 || key.startsWith("java/")) return false;
        for (String s = key; !s.equals("java/lang/Object") && !s.equals("java/lang/Enum"); s = node(s).superName) {
            if (node(s) == null || declaresHash(node(s)) || node(s).superName == null) return false;
        }
        Deque<String> todo = new ArrayDeque<>(List.of(key));
        while (!todo.isEmpty()) for (String sub : subclasses.getOrDefault(todo.pop(), List.of())) {
            if (declaresHash(node(sub))) return false;
            todo.add(sub);
        }
        return true;
    }
    static String keyType(FieldNode f) {
        if (f == null || f.signature == null) return null;
        int i = f.signature.indexOf('<');
        if (i < 0 || f.signature.charAt(i + 1) != 'L') return null;
        String s = f.signature.substring(i + 2);
        int end = 0;
        while (";<".indexOf(s.charAt(end)) < 0) end++;
        return s.substring(0, end);
    }

    static void analyze(ClassNode c, List<Site> sites) throws AnalyzerException {
        for (FieldNode f : c.fields) fieldNodes.put(c.name + "." + f.name, f);
        for (MethodNode m : c.methods) {
            if (m.instructions.size() == 0) continue;
            Map<AbstractInsnNode, Uses> found = new IdentityHashMap<>();
            for (AbstractInsnNode i : m.instructions) {
                String type = null;
                if (i.getOpcode() == NEW && TARGETS.containsKey(((TypeInsnNode) i).desc)) type = ((TypeInsnNode) i).desc;
                if (i instanceof MethodInsnNode x && x.getOpcode() == INVOKESTATIC && x.desc.startsWith("()")) type = FACTORIES.get(x.owner + "." + x.name);
                if (type != null) {
                    Uses u = new Uses();
                    found.put(i, u);
                    sites.add(new Site(c, m, i, type, u));
                } else if ((i.getOpcode() == GETFIELD || i.getOpcode() == GETSTATIC) && isCollection(((FieldInsnNode) i).desc)) {
                    FieldInsnNode g = (FieldInsnNode) i;
                    found.put(i, fieldUses.computeIfAbsent(g.owner + "." + g.name, k -> new Uses()));
                }
            }
            if (found.isEmpty()) continue;
            Frame<SourceValue>[] frames = new Analyzer<>(new Origins()).analyze(c.name, m);
            int index = -1;
            for (AbstractInsnNode i : m.instructions) {
                Frame<SourceValue> f = frames[++index];
                if (f != null) consume(m, i, f, found);
            }
        }
    }
    static boolean isCollection(String desc) { return desc.startsWith("Ljava/util/") || desc.startsWith("Ljava/lang/Iterable"); }

    static void consume(MethodNode m, AbstractInsnNode i, Frame<SourceValue> f, Map<AbstractInsnNode, Uses> found) {
        int top = f.getStackSize() - 1;
        switch (i.getOpcode()) {
            case INVOKEVIRTUAL, INVOKEINTERFACE, INVOKESPECIAL, INVOKESTATIC -> {
                MethodInsnNode x = (MethodInsnNode) i;
                Type[] args = Type.getArgumentTypes(x.desc);
                for (int a = args.length - 1; a >= 0; a--) escape(f.getStack(top--), args[a].getDescriptor(), found);
                if (x.getOpcode() != INVOKESTATIC) each(f.getStack(top), found, (u, t) -> {
                    u.calls.add(x.name);
                    if (x.getOpcode() == INVOKESPECIAL) { if (!CTORS.contains(x.desc)) u.typeProblem = "constructor " + x.desc; }
                    else if (t != null && !fits("L" + x.owner + ";", t)) u.typeProblem = "called as " + x.owner;
                });
            }
            case INVOKEDYNAMIC -> {
                Type[] args = Type.getArgumentTypes(((InvokeDynamicInsnNode) i).desc);
                for (int a = args.length - 1; a >= 0; a--) escape(f.getStack(top--), args[a].getDescriptor(), found);
            }
            case PUTFIELD, PUTSTATIC -> {
                FieldInsnNode p = (FieldInsnNode) i;
                each(f.getStack(top), found, (u, t) -> {
                    u.fields.add(p.owner + "." + p.name);
                    if (t != null && !fits(p.desc, t)) u.typeProblem = "field type " + p.desc;
                });
            }
            case ARETURN -> escape(f.getStack(top), Type.getReturnType(m.desc).getDescriptor(), found);
            case AASTORE -> escape(f.getStack(top), "Ljava/lang/Object;", found);
            case CHECKCAST, INSTANCEOF -> {
                String d = ((TypeInsnNode) i).desc;
                each(f.getStack(top), found, (u, t) -> { if (t != null && (d.startsWith("[") || !fits("L" + d + ";", t))) u.typeProblem = "cast to " + d; });
            }
            default -> { }
        }
    }
    interface Visit { void accept(Uses u, String type); }
    static void each(SourceValue v, Map<AbstractInsnNode, Uses> found, Visit visit) {
        for (AbstractInsnNode s : v.insns) {
            Uses u = found.get(s);
            if (u == null) continue;
            String type = s.getOpcode() == NEW ? ((TypeInsnNode) s).desc
                : s instanceof MethodInsnNode x ? FACTORIES.get(x.owner + "." + x.name) : null;
            if (v.insns.size() > 1) u.mixed = true;
            visit.accept(u, type);
        }
    }
    static void escape(SourceValue v, String desc, Map<AbstractInsnNode, Uses> found) {
        each(v, found, (u, t) -> {
            u.escapes = true;
            // an Object slot is usually a type variable: the caller may cast the value back to ArrayList (Util.make)
            if (t != null && (desc.equals("Ljava/lang/Object;") || !fits(desc, t))) u.typeProblem = "passed as " + desc;
        });
    }

    /** null when the replacement is safe, otherwise the reason to keep the java.util collection. */
    static String reject(Site s) {
        Uses u = s.uses();
        if (u.typeProblem != null) return u.typeProblem;
        String kind = TARGETS.get(s.type()).kind();
        if (kind.equals("list")) return null;
        if (u.escapes) return "escapes the method";
        Set<String> calls = new TreeSet<>(u.calls);
        boolean identity = !u.fields.isEmpty();
        for (String name : u.fields) {
            FieldNode f = fieldNodes.get(name);
            if (f == null) return "unknown field";
            if ((f.access & (ACC_PUBLIC | ACC_PROTECTED)) != 0) return "field visible to plugins";
            Uses all = fieldUses.get(name);
            if (all != null) {
                if (all.escapes || !all.fields.isEmpty()) return "field escapes";
                calls.addAll(all.calls);
            }
            String key = keyType(f);
            identity &= key != null && identityHashed(key);
        }
        calls.removeAll(KEYED);
        if (kind.equals("linked") || kind.equals("identity") || identity) calls.removeAll(ITERATION);
        return calls.isEmpty() ? null : "order or entry dependent: " + calls;
    }

    static void replace(Site s) {
        String to = TARGETS.get(s.type()).type();
        if (s.insn() instanceof TypeInsnNode n) { n.desc = to; return; }
        InsnList l = new InsnList();
        l.add(new TypeInsnNode(NEW, to));
        l.add(new InsnNode(DUP));
        l.add(new MethodInsnNode(INVOKESPECIAL, to, "<init>", "()V", false));
        s.method().instructions.insertBefore(s.insn(), l);
        s.method().instructions.remove(s.insn());
    }
    /** Constructor calls must follow their NEW; javac nests them like brackets, so origins are resolved per call. */
    static void replaceConstructors(ClassNode c, MethodNode m, Set<AbstractInsnNode> chosen, Map<AbstractInsnNode, String> old) throws AnalyzerException {
        Frame<SourceValue>[] frames = new Analyzer<>(new Origins()).analyze(c.name, m);
        int index = -1;
        for (AbstractInsnNode i : m.instructions) {
            Frame<SourceValue> f = frames[++index];
            if (f == null || i.getOpcode() != INVOKESPECIAL || !((MethodInsnNode) i).name.equals("<init>")) continue;
            MethodInsnNode x = (MethodInsnNode) i;
            SourceValue r = f.getStack(f.getStackSize() - 1 - Type.getArgumentTypes(x.desc).length);
            for (AbstractInsnNode s : r.insns) if (chosen.contains(s) && x.owner.equals(old.get(s))) { old.put(i, "ctor"); }
        }
    }

    static List<ClassNode> load(Path jar, int flags) throws IOException {
        List<ClassNode> out = new ArrayList<>();
        try (JarFile j = new JarFile(jar.toFile())) {
            for (JarEntry e : Collections.list(j.entries())) {
                if (!e.getName().endsWith(".class") || e.getName().startsWith("META-INF/") || e.getName().endsWith("module-info.class")) continue;
                ClassNode c = new ClassNode();
                new ClassReader(j.getInputStream(e).readAllBytes()).accept(c, flags);
                out.add(c);
            }
        }
        return out;
    }

    public static void main(String[] a) throws Exception {
        Set<String> kinds = Set.of(a[3].split(","));
        for (int i = 4; i < a.length; i++) for (ClassNode c : load(Path.of(a[i]), ClassReader.SKIP_CODE)) world.putIfAbsent(c.name, c);
        List<ClassNode> mine = load(Path.of(a[0]), 0);
        for (ClassNode c : mine) world.put(c.name, c);
        for (ClassNode c : List.copyOf(world.values())) if (c != null && c.superName != null) subclasses.computeIfAbsent(c.superName, k -> new ArrayList<>()).add(c.name);

        List<Site> sites = new ArrayList<>();
        for (ClassNode c : mine) analyze(c, sites);
        Map<MethodNode, Map<AbstractInsnNode, Site>> chosen = new LinkedHashMap<>();
        List<String> report = new ArrayList<>();
        Map<String, Integer> summary = new TreeMap<>();
        for (Site s : sites) {
            String why = kinds.contains(TARGETS.get(s.type()).kind()) ? reject(s) : "kind disabled";
            String simple = s.type().substring(U.length());
            summary.merge(simple + (why == null ? " converted" : " kept: " + why.replaceAll("[:(].*| (as|to|type) .*", "")), 1, Integer::sum);
            report.add((why == null ? "CONVERT " : "KEEP    ") + simple + " " + s.owner().name + "." + s.method().name + (why == null ? "" : "  -- " + why));
            if (why == null) chosen.computeIfAbsent(s.method(), k -> new IdentityHashMap<>()).put(s.insn(), s);
        }
        Set<String> changed = new HashSet<>();
        for (ClassNode c : mine) for (MethodNode m : c.methods) {
            Map<AbstractInsnNode, Site> picked = chosen.get(m);
            if (picked == null) continue;
            changed.add(c.name);
            Map<AbstractInsnNode, String> old = new IdentityHashMap<>();
            picked.forEach((i, s) -> { if (i.getOpcode() == NEW) old.put(i, s.type()); });
            replaceConstructors(c, m, picked.keySet(), old);
            old.forEach((i, t) -> { if (i instanceof MethodInsnNode x) x.owner = TARGETS.get(x.owner).type(); });
            picked.values().forEach(FastUtilConverter::replace);
        }
        Map<String, byte[]> out = new HashMap<>();
        for (ClassNode c : mine) if (changed.contains(c.name)) {
            ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
                @Override protected String getCommonSuperClass(String x, String y) {
                    if (isInterface(x) || isInterface(y)) return "java/lang/Object";
                    for (String s = x; s != null; s = node(s) == null ? null : node(s).superName) if (subtype(y, s)) return s;
                    return "java/lang/Object";
                }
            };
            c.accept(w);
            out.put(c.name + ".class", w.toByteArray());
        }
        try (JarFile in = new JarFile(a[0]); JarOutputStream o = new JarOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(a[1]))))) {
            for (JarEntry e : Collections.list(in.entries())) {
                JarEntry n = new JarEntry(e.getName());
                n.setTime(e.getTime());
                o.putNextEntry(n);
                byte[] b = out.get(e.getName());
                if (b != null) o.write(b); else in.getInputStream(e).transferTo(o);
                o.closeEntry();
            }
        }
        Collections.sort(report);
        Files.write(Path.of(a[2]), report);
        summary.forEach((k, v) -> System.out.println(v + "\t" + k));
        System.out.println(changed.size() + " classes changed");
    }
}
