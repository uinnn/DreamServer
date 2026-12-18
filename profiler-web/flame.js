// Flame graph on a canvas (fast with hundreds of thousands of nodes) + attribution of CPU time to plugins.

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
  return (frameIndex) => {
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
  };
}

/**
 * Time per owner. A sample counts for the deepest plugin on its stack (the plugin that asked for the work);
 * samples without a plugin count for the owner of the leaf frame.
 */
export function timeByOwner(report, thread) {
  const owner = ownerResolver(report);
  const n = thread.frame.length;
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
  void n;
  return [...result.values()].sort((a, b) => b.samples - a.samples);
}

export function childrenOf(t) {
  if (t.kids) return t.kids;
  t.kids = Array.from({ length: t.frame.length }, () => []);
  for (let i = 1; i < t.frame.length; i++) t.kids[t.parent[i]].push(i);
  for (const k of t.kids) k.sort((a, b) => t.total[b] - t.total[a]);
  return t.kids;
}

/** Bottom-up tree: roots are the leaf methods (self time), children are their callers. */
export function invert(t) {
  if (t.inverted) return t.inverted;
  const frame = [-1], parent = [-1], total = [0], self = [0];
  const edges = new Map();
  for (let leaf = 1; leaf < t.frame.length; leaf++) {
    const count = t.self[leaf];
    if (!count) continue;
    total[0] += count;
    let node = 0;
    for (let cur = leaf; cur > 0; cur = t.parent[cur]) {
      const key = node * 4194304 + t.frame[cur];
      let child = edges.get(key);
      if (child === undefined) {
        child = frame.length;
        frame.push(t.frame[cur]); parent.push(node); total.push(0); self.push(0);
        edges.set(key, child);
      }
      total[child] += count;
      node = child;
    }
    self[node] += count;
  }
  t.inverted = { name: t.name, samples: t.samples, frame, parent, total, self };
  return t.inverted;
}

// ---------------------------------------------------------------- flame graph widget
const ROW = 18;

/**
 * Mounts an interactive flame graph in el. opts: { report, thread, intervalMs, tip, onSelect }.
 * Click = zoom into a frame, click the root bar or "Reset" = zoom out, search highlights matches.
 */
export function mountFlame(el, opts) {
  const { report } = opts;
  const owner = ownerResolver(report);
  el.innerHTML = `
    <div class="flame-bar">
      <div class="seg" role="tablist">
        <button class="on" data-mode="down" type="button">De cima para baixo</button>
        <button data-mode="up" type="button">De baixo para cima</button>
      </div>
      <input class="search" type="search" placeholder="Buscar método ou pacote…" aria-label="Buscar no flame graph">
      <span class="flame-match muted"></span>
      <button class="btn ghost reset" type="button">Resetar zoom</button>
    </div>
    <div class="flame-path mono muted"></div>
    <canvas class="flame" aria-label="Flame graph"></canvas>`;
  const canvas = el.querySelector("canvas");
  const pathEl = el.querySelector(".flame-path");
  const matchEl = el.querySelector(".flame-match");
  let mode = "down", tree = opts.thread, focus = 0, query = "", layout = [];

  const ctx = canvas.getContext("2d");
  const colors = () => {
    const s = getComputedStyle(document.documentElement);
    return {
      text: s.getPropertyValue("--on-local").trim(),
      textAlt: s.getPropertyValue("--text").trim(),
      line: s.getPropertyValue("--surface").trim(),
      match: s.getPropertyValue("--danger").trim(),
      palette: {
        Minecraft: "#c8f031", "Paper (Moonrise)": "#7fd8a6", Paper: "#7fd8a6", "Paper (CraftBukkit)": "#7fd8a6", "Paper (Spigot)": "#7fd8a6",
        "Bukkit API": "#8fb3ff", DreamServer: "#c9a6ff", Java: "#9b9ba2", "Netty (rede)": "#6fc3df", spark: "#f6c343",
      },
    };
  };
  const pluginColor = (name) => {
    let h = 0;
    for (const c of name) h = (h * 31 + c.charCodeAt(0)) >>> 0;
    return `hsl(${(h % 50) + 10}, 90%, 62%)`; // warm tones: plugins stand out from the green server code
  };

  function current() {
    return mode === "down" ? tree : invert(tree);
  }

  function draw() {
    const t = current();
    const kids = childrenOf(t);
    const width = el.clientWidth || 800;
    // depth of the visible part, to size the canvas
    layout = [];
    const base = t.total[focus] || 1;
    let maxDepth = 0;
    const path = [];
    for (let p = focus; p > 0; p = t.parent[p]) path.unshift(p);
    const stack = [[focus, 0, 0]];
    while (stack.length) {
      const [node, x, depth] = stack.pop();
      const w = (t.total[node] / base) * width;
      if (w < 0.4) continue;
      layout.push([node, x, depth, w]);
      if (depth > maxDepth) maxDepth = depth;
      let cx = x;
      for (const k of kids[node]) {
        stack.push([k, cx, depth + 1]);
        cx += (t.total[k] / base) * width;
      }
    }
    const ratio = window.devicePixelRatio || 1;
    const height = (maxDepth + 1) * ROW;
    canvas.style.height = height + "px";
    canvas.width = width * ratio;
    canvas.height = height * ratio;
    ctx.setTransform(ratio, 0, 0, ratio, 0, 0);
    ctx.font = "11px ui-monospace, Consolas, monospace";
    ctx.textBaseline = "middle";
    const c = colors();
    const q = query.toLowerCase();
    let matched = 0;
    for (const [node, x, depth, w] of layout) {
      const y = depth * ROW;
      const name = node === 0 ? "todas as amostras" : report.frames[t.frame[node]] || "?";
      const o = node === 0 ? { name: "", plugin: false } : owner(t.frame[node]);
      const hit = q && node !== 0 && name.toLowerCase().includes(q);
      if (hit) matched += node === focus ? 0 : 1;
      ctx.fillStyle = hit ? c.match : node === 0 ? "#6b6b73" : o.plugin ? pluginColor(o.name) : c.palette[o.name] || "#b8b8a8";
      ctx.globalAlpha = q && !hit ? 0.35 : 1;
      ctx.fillRect(x, y, Math.max(0.5, w - 0.5), ROW - 1);
      if (!hit && node !== 0) { // same owner colour, lightness varied per method so neighbours can be told apart
        const [tone, alpha] = shade(name);
        ctx.fillStyle = tone;
        ctx.globalAlpha = (q ? 0.35 : 1) * alpha;
        ctx.fillRect(x, y, Math.max(0.5, w - 0.5), ROW - 1);
      }
      if (w > 40) {
        ctx.fillStyle = "#0b0b0c";
        const short = node === 0 ? name : name.slice(name.lastIndexOf(".", name.lastIndexOf(".") - 1) + 1);
        const label = fit(ctx, short, w - 8);
        if (label) ctx.fillText(label, x + 4, y + ROW / 2);
      }
    }
    ctx.globalAlpha = 1;
    matchEl.textContent = q ? `${matched} trechos encontrados` : "";
    pathEl.textContent = path.length ? "Zoom: " + path.map((p) => shortName(report.frames[t.frame[p]])).join(" › ") : "";
  }

  function nodeAt(ev) {
    const rect = canvas.getBoundingClientRect();
    const px = ev.clientX - rect.left, py = ev.clientY - rect.top;
    const depth = Math.floor(py / ROW);
    for (let i = layout.length - 1; i >= 0; i--) {
      const [node, x, d, w] = layout[i];
      if (d === depth && px >= x && px <= x + w) return node;
    }
    return -1;
  }

  canvas.addEventListener("mousemove", (ev) => {
    const node = nodeAt(ev);
    if (node < 0) { opts.tip.hidden = true; return; }
    const t = current();
    const name = node === 0 ? "Todas as amostras" : report.frames[t.frame[node]];
    const o = node === 0 ? null : owner(t.frame[node]);
    const total = t.total[node], all = t.total[0] || 1;
    opts.tip.innerHTML = `<b>${escapeHtml(name)}</b>${o ? `<div class="muted">${escapeHtml(o.name)}${o.plugin ? " (plugin)" : ""}</div>` : ""}
      <div>${(total / all * 100).toFixed(2)}% do total · ${fmtMs(total * opts.intervalMs)}</div>
      ${node ? `<div class="muted">próprio: ${(t.self[node] / all * 100).toFixed(2)}% · ${fmtMs(t.self[node] * opts.intervalMs)}</div>` : ""}`;
    opts.tip.hidden = false;
    opts.tip.style.left = Math.min(innerWidth - opts.tip.offsetWidth - 8, ev.clientX + 14) + "px";
    opts.tip.style.top = ev.clientY + 14 + "px";
  });
  canvas.addEventListener("mouseleave", () => { opts.tip.hidden = true; });
  canvas.addEventListener("click", (ev) => {
    const node = nodeAt(ev);
    if (node < 0) return;
    focus = node === focus ? Math.max(0, current().parent[node]) : node;
    draw();
  });
  el.querySelector(".reset").addEventListener("click", () => { focus = 0; draw(); });
  el.querySelector(".search").addEventListener("input", (ev) => { query = ev.target.value.trim(); draw(); });
  el.querySelectorAll("[data-mode]").forEach((b) => b.addEventListener("click", () => {
    el.querySelectorAll("[data-mode]").forEach((x) => x.classList.toggle("on", x === b));
    mode = b.dataset.mode;
    focus = 0;
    draw();
  }));
  draw();
  return {
    setThread(thread) { tree = thread; focus = 0; draw(); },
    redraw: draw,
  };
}

const shadeCache = new Map();
function shade(name) {
  let out = shadeCache.get(name);
  if (out) return out;
  let h = 0;
  for (let i = 0; i < name.length; i++) h = (h * 33 + name.charCodeAt(i)) >>> 0;
  out = [h & 1 ? "#000" : "#fff", (h % 23) / 100];
  shadeCache.set(name, out);
  return out;
}

function fit(ctx, text, max) {
  if (ctx.measureText(text).width <= max) return text;
  let lo = 0, hi = text.length;
  while (lo < hi) {
    const mid = (lo + hi + 1) >> 1;
    if (ctx.measureText(text.slice(0, mid) + "…").width <= max) lo = mid; else hi = mid - 1;
  }
  return lo > 2 ? text.slice(0, lo) + "…" : "";
}
const shortName = (f) => (f || "").slice((f || "").lastIndexOf(".", (f || "").lastIndexOf(".") - 1) + 1);
const fmtMs = (ms) => (ms >= 1000 ? (ms / 1000).toFixed(1) + " s" : Math.round(ms) + " ms");
const escapeHtml = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
