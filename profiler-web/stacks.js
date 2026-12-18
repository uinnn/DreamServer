// CPU samples: who each piece of code belongs to, time per owner and the stacks of one plugin.

// ---------------------------------------------------------------- owners: who a frame belongs to
const BUILTIN = [
  ["com.dreamserver.", "DreamServer"],
  ["net.minecraft.", "Minecraft"],
  ["com.mojang.", "Minecraft"],
  ["ca.spottedleaf.", "Paper (Moonrise)"],
  ["io.papermc.", "Paper"],
  ["com.destroystokyo.paper.", "Paper"],
  ["org.bukkit.craftbukkit.", "Paper (CraftBukkit)"],
  ["org.bukkit.", "Bukkit API"],
  ["org.spigotmc.", "Paper (Spigot)"],
  ["me.lucko.spark.", "spark"],
  ["io.netty.", "Netty (rede)"],
  ["it.unimi.dsi.fastutil.", "fastutil"],
  ["com.google.", "Google libs"],
  ["org.slf4j.", "Log"],
  ["org.apache.logging.", "Log"],
  ["java.", "Java"],
  ["javax.", "Java"],
  ["jdk.", "Java"],
  ["sun.", "Java"],
  ["com.sun.", "Java"],
];

export const LIBRARIES = new Set(["Java", "fastutil", "Google libs", "Log", "Outros (bibliotecas)"]);

/**
 * The path most samples share: from the root, follow the heaviest child while it holds at least half of the
 * samples. Returns the frames of that path (useful as "what the thread was doing").
 */
export function dominantPath(report, thread) {
  const kids = childrenOf(thread);
  const all = thread.total[0] || 1;
  const path = [];
  let node = 0;
  while (kids[node].length) {
    const next = kids[node][0];
    if (thread.total[next] / all < 0.5) break;
    path.push(next);
    node = next;
  }
  return path.map((n) => ({ name: report.frames[thread.frame[n]], share: thread.total[n] / all }));
}

/** Builds a frame -> owner function from the plugin list (each plugin owns the package of its main class). */
export function ownerResolver(report) {
  if (report.owners) return report.owners;
  const plugins = report.plugins
    .filter((p) => p.main && p.main.includes("."))
    .map((p) => {
      const parts = p.main.split(".");
      // package of the main class; keep at least 2 segments so "me.x.Main" still matches "me.x."
      const pkg = parts.slice(0, Math.max(2, parts.length - 1)).join(".") + ".";
      return [pkg, p.name];
    })
    .sort((a, b) => b[0].length - a[0].length);
  const cache = new Map();
  return (report.owners = (frameIndex) => {
    let owner = cache.get(frameIndex);
    if (owner) return owner;
    const name = report.frames[frameIndex] || "";
    owner = plugins.find(([pkg]) => name.startsWith(pkg))?.[1];
    if (owner) owner = { name: owner, plugin: true };
    else {
      const hit = BUILTIN.find(([pkg]) => name.startsWith(pkg));
      owner = { name: hit ? hit[1] : "Outros (bibliotecas)", plugin: false };
    }
    cache.set(frameIndex, owner);
    return owner;
  });
}
/** Owner of a class or method by its name. */
export const ownerOfName = (name) => BUILTIN.find(([pkg]) => name.startsWith(pkg))?.[1] || "Outros (bibliotecas)";

/**
 * Time per owner. A sample counts for the deepest plugin on its stack (the plugin that asked for the work);
 * samples without a plugin count for the owner of the leaf frame.
 */
export function timeByOwner(report, thread) {
  const owner = ownerResolver(report);
  const kids = childrenOf(thread);
  const result = new Map();
  const stack = [[0, null, null]];
  while (stack.length) {
    const [node, plugin, code] = stack.pop();
    let current = plugin, lastCode = code;
    if (node !== 0) {
      const o = owner(thread.frame[node]);
      if (o.plugin) current = o.name;
      if (!LIBRARIES.has(o.name)) lastCode = o.name;
      const self = thread.self[node];
      if (self) {
        // a leaf in a library (fastutil, Java collections...) counts for the code that called it
        const key = current || (LIBRARIES.has(o.name) && lastCode ? lastCode : o.name);
        const entry = result.get(key) || { name: key, plugin: !!current || o.plugin, samples: 0 };
        entry.samples += self;
        result.set(key, entry);
      }
    }
    for (const k of kids[node]) stack.push([k, current, lastCode]);
  }
  return [...result.values()].sort((a, b) => b.samples - a.samples);
}

export function childrenOf(t) {
  if (t.kids) return t.kids;
  t.kids = Array.from({ length: t.frame.length }, () => []);
  for (let i = 1; i < t.frame.length; i++) t.kids[t.parent[i]].push(i);
  for (const k of t.kids) k.sort((a, b) => t.total[b] - t.total[a]);
  return t.kids;
}

/** Plugins on the stacks of a thread, with the samples that pass through each: [[name, samples]]. */
export function pluginsOf(report, thread) {
  const owner = ownerResolver(report), kids = childrenOf(thread), found = new Map(), stack = [[0, []]];
  while (stack.length) {
    let [node, seen] = stack.pop();
    const o = node ? owner(thread.frame[node]) : null;
    if (o?.plugin && !seen.includes(o.name)) { seen = [...seen, o.name]; found.set(o.name, (found.get(o.name) || 0) + thread.total[node]); }
    for (const k of kids[node]) stack.push([k, seen]);
  }
  return [...found].sort((a, b) => b[1] - a[1]);
}

/**
 * The same thread with only the stacks that pass through one plugin: what it did and, above it, who called it.
 * base keeps the samples of the whole thread, so percentages still mean "of the thread".
 */
export function onlyPlugin(report, thread, plugin) {
  const owner = ownerResolver(report), kids = childrenOf(thread), order = [], inside = [], keep = [], stack = [[0, false]];
  while (stack.length) {
    const [node, parentInside] = stack.pop();
    inside[node] = parentInside || (node > 0 && owner(thread.frame[node]).name === plugin);
    order.push(node);
    for (const k of kids[node]) stack.push([k, inside[node]]);
  }
  for (let i = order.length - 1; i >= 0; i--) { // children come after their parent, so backwards adds them up
    const node = order[i];
    keep[node] = (keep[node] || 0) + (inside[node] ? thread.self[node] : 0);
    if (node) keep[thread.parent[node]] = (keep[thread.parent[node]] || 0) + keep[node];
  }
  const out = { name: thread.name, samples: keep[0], base: thread.total[0], plugin, frame: [], parent: [], total: [], self: [] }, index = new Map();
  for (const node of order) {
    if (node && !keep[node]) continue;
    index.set(node, out.frame.length);
    out.frame.push(thread.frame[node]); out.parent.push(node ? index.get(thread.parent[node]) : -1);
    out.total.push(keep[node]); out.self.push(inside[node] ? thread.self[node] : 0);
  }
  return out;
}
