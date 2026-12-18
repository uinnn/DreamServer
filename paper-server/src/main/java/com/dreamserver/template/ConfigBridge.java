package com.dreamserver.template;

import io.papermc.paper.configuration.type.number.IntOr;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;

/**
 * Lets templates set any Paper configuration value:
 * {@code paper-world.<path>} (per world, e.g. {@code paper-world.entities.spawning.per-player-mob-spawns}) and
 * {@code paper-global.<path>} (e.g. {@code paper-global.chunk-loading-basic.player-max-chunk-send-rate}).
 * Path segments use the kebab-case names of paper-world-defaults.yml / paper-global.yml.
 *
 * <p>Values are written into the live configuration objects, not into Paper's files. The original value
 * is remembered and restored when a template stops setting the key. {@code /paper reload} re-reads
 * Paper's files; run {@code /dream template reload} afterwards.</p>
 */
public final class ConfigBridge {

    public static final String WORLD_PREFIX = "paper-world.";
    public static final String GLOBAL_PREFIX = "paper-global.";

    private record Target(Object holder, Field field) {
    }

    /** Per config root: key -> original value. */
    private static final Map<Object, Map<String, Object>> ORIGINALS = new IdentityHashMap<>();

    private ConfigBridge() {
    }

    /** Restores what a previous apply changed, then applies the keys with the given prefix. */
    public static synchronized void apply(final Object root, final String prefix, final Map<String, Object> values, final List<String> warnings) {
        final Map<String, Object> originals = ORIGINALS.computeIfAbsent(root, r -> new HashMap<>());
        for (final Map.Entry<String, Object> original : originals.entrySet()) {
            final Target target = resolve(root, original.getKey(), null);
            if (target != null) {
                try {
                    target.field().set(target.holder(), original.getValue());
                } catch (final ReflectiveOperationException ignored) {
                }
            }
        }
        originals.clear();
        for (final Map.Entry<String, Object> entry : values.entrySet()) {
            if (!entry.getKey().startsWith(prefix)) {
                continue;
            }
            final String path = entry.getKey().substring(prefix.length());
            final Target target = resolve(root, path, warnings == null ? null : msg -> warnings.add(entry.getKey() + ": " + msg));
            if (target == null) {
                continue;
            }
            try {
                final Object converted = convert(target.field().getType(), entry.getValue());
                if (!originals.containsKey(path)) {
                    originals.put(path, target.field().get(target.holder()));
                }
                target.field().set(target.holder(), converted);
            } catch (final IllegalArgumentException | ReflectiveOperationException ex) {
                if (warnings != null) {
                    warnings.add(entry.getKey() + ": cannot set " + target.field().getType().getSimpleName() + " to '" + entry.getValue() + "'");
                }
            }
        }
    }

    /** Current value of an option, or null when this version of Paper does not have it. */
    public static synchronized Object read(final Object root, final String path) {
        final Target target = resolve(root, path, null);
        try {
            return target == null ? null : target.field().get(target.holder());
        } catch (final ReflectiveOperationException ex) {
            return null;
        }
    }

    private interface Reporter {
        void report(String message);
    }

    private static Target resolve(final Object root, final String path, final Reporter reporter) {
        Object holder = root;
        final String[] segments = path.split("\\.");
        for (int i = 0; i < segments.length; i++) {
            final Field field = findField(holder.getClass(), camel(segments[i]));
            if (field == null) {
                if (reporter != null) reporter.report("no option '" + segments[i] + "' in " + holder.getClass().getSimpleName());
                return null;
            }
            if (Modifier.isStatic(field.getModifiers())) {
                if (reporter != null) reporter.report("'" + segments[i] + "' is not configurable");
                return null;
            }
            field.setAccessible(true);
            if (i == segments.length - 1) {
                if (!isSupported(field.getType())) {
                    if (reporter != null) reporter.report("type " + field.getType().getSimpleName() + " is not supported by templates yet");
                    return null;
                }
                return new Target(holder, field);
            }
            try {
                holder = field.get(holder);
            } catch (final ReflectiveOperationException ex) {
                return null;
            }
            if (holder == null) {
                if (reporter != null) reporter.report("section '" + segments[i] + "' is not set");
                return null;
            }
        }
        return null;
    }

    private static Field findField(Class<?> type, final String name) {
        while (type != null && type != Object.class) {
            try {
                return type.getDeclaredField(name);
            } catch (final NoSuchFieldException ignored) {
                type = type.getSuperclass();
            }
        }
        return null;
    }

    private static String camel(final String kebab) {
        final StringBuilder sb = new StringBuilder(kebab.length());
        boolean upper = false;
        for (final char c : kebab.toCharArray()) {
            if (c == '-' || c == '_') {
                upper = true;
            } else {
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
        }
        return sb.toString();
    }

    private static boolean isSupported(final Class<?> type) {
        return type.isPrimitive() || type == Boolean.class || type == Integer.class || type == Long.class || type == Double.class
            || type == Float.class || type == String.class || type.isEnum()
            || type == IntOr.Default.class || type == IntOr.Disabled.class;
    }

    private static int integer(final String text) {
        return Integer.parseInt(text); // NumberFormatException is an IllegalArgumentException: reported as a wrong value
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object convert(final Class<?> type, final Object value) {
        final String text = String.valueOf(value).trim();
        if (type == boolean.class || type == Boolean.class) {
            if (!text.equalsIgnoreCase("true") && !text.equalsIgnoreCase("false")) throw new IllegalArgumentException();
            return Boolean.parseBoolean(text);
        }
        if (type == int.class || type == Integer.class) return value instanceof Number n ? n.intValue() : Integer.parseInt(text);
        if (type == long.class || type == Long.class) return value instanceof Number n ? n.longValue() : Long.parseLong(text);
        if (type == double.class || type == Double.class) return value instanceof Number n ? n.doubleValue() : Double.parseDouble(text);
        if (type == float.class || type == Float.class) return value instanceof Number n ? n.floatValue() : Float.parseFloat(text);
        if (type == String.class) return text;
        // "a number, or the word default / disabled"; a negative number means the word, as in Paper's files
        if (type == IntOr.Default.class) return text.equalsIgnoreCase("default") || integer(text) < 0 ? IntOr.Default.USE_DEFAULT : new IntOr.Default(OptionalInt.of(integer(text)));
        if (type == IntOr.Disabled.class) return text.equalsIgnoreCase("disabled") || integer(text) < 0 ? IntOr.Disabled.DISABLED : new IntOr.Disabled(OptionalInt.of(integer(text)));
        if (type.isEnum()) {
            for (final Object constant : type.getEnumConstants()) {
                if (((Enum) constant).name().equalsIgnoreCase(text.replace('-', '_'))) return constant;
            }
        }
        throw new IllegalArgumentException();
    }
}
