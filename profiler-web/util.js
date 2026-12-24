// Formatting and small page pieces shared by every page.
export const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
const formats = []; // one per number of digits: making a formatter is the slow part
export const fmt = (n, d = 1) => (n == null || isNaN(n) ? "–" : (formats[d] ||= new Intl.NumberFormat("pt-BR", { maximumFractionDigits: d, minimumFractionDigits: 0 })).format(Number(n)));
export const pct = (f, d = 1) => fmt(f * 100, d) + "%";
export const avg = (a) => (a.length ? a.reduce((x, y) => x + y, 0) / a.length : 0);
export const sum = (a) => a.reduce((x, y) => x + y, 0);
export const peak = (a) => a.reduce((x, y) => Math.max(x, y), 0);
export const known = (a) => a.some((v) => v >= 0);
export function bytes(b) {
  if (b == null) return "–";
  const u = ["B", "KB", "MB", "GB", "TB"];
  let i = 0;
  while (Math.abs(b) >= 1024 && i < u.length - 1) { b /= 1024; i++; }
  return fmt(b, i < 2 ? 0 : 1) + " " + u[i];
}
export function dur(ms) {
  const s = Math.round(ms / 1000);
  if (s < 60) return (ms < 10000 ? fmt(ms / 1000, 1) : s) + " s";
  const m = Math.floor(s / 60);
  return m < 60 ? `${m} min ${s % 60} s` : `${Math.floor(m / 60)} h ${m % 60} min`;
}
/** Milliseconds of a tick. */
export const ms = (v) => (v >= 100 ? fmt(v, 0) : v >= 1 ? fmt(v, 2) : fmt(v, 3)) + " ms";
/** Nanoseconds in the unit that reads best. */
export const ns = (v) => (v >= 1e9 ? fmt(v / 1e9, 2) + " s" : v >= 1e6 ? fmt(v / 1e6, 2) + " ms" : fmt(v / 1e3, 1) + " µs");
export const css = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
export const level = (v, good, warn) => (v <= good ? "good" : v <= warn ? "warn" : "bad");
export function idDate(id) {
  const [d, t] = id.split("-");
  return new Date(+d.slice(0, 4), +d.slice(4, 6) - 1, +d.slice(6, 8), +t.slice(0, 2), +t.slice(2, 4), +t.slice(4, 6));
}
export const isAuto = (id) => id.endsWith("-auto");
export const isBackground = (id) => id.endsWith("-bg");
export const isMemory = (id) => id.endsWith("-mem");
export const short = (id) => String(id).replace(/^minecraft:/, "");
export const simple = (cls) => String(cls).replace(/\/0x[0-9a-f]+/, "").split(".").pop();
export function splitFrame(f) {
  const i = f.lastIndexOf(".", f.lastIndexOf(".") - 1);
  return i < 0 ? ["", f] : [f.slice(0, i + 1), f.slice(i + 1)];
}
export function column(r, name) {
  const i = r.seconds.columns.indexOf(name);
  return r.seconds.rows.map((row) => row[i]);
}
export function worldKey(name) {
  if (name.endsWith("_nether")) return "minecraft:the_nether";
  if (name.endsWith("_the_end")) return "minecraft:the_end";
  return "minecraft:overworld";
}
export const tpCommand = (world, x, y, z) => `/execute in ${worldKey(world)} run tp @s ${x} ${y} ${z}`;

// ---------------------------------------------------------------- page pieces
export const card = (title, body, extra = "", cls = "") =>
  `<div class="card ${cls}"><h2>${title}${extra ? `<small>${extra}</small>` : ""}</h2>${body}</div>`;
export const stat = (label, value, hint = "", cls = "") =>
  `<div class="card stat ${cls}"><div class="label">${label}</div><div class="value">${value}</div>${hint ? `<div class="hint">${hint}</div>` : ""}</div>`;
export const bar = (f, color = "") => `<div class="bar"><i style="width:${Math.min(100, Math.max(0, f * 100))}%${color ? ";background:" + color : ""}"></i></div>`;
export const pill = (text, cls = "") => `<span class="pill ${cls}">${esc(text)}</span>`;
export const empty = (text) => `<p class="muted none">${text}</p>`;
export const copyButton = (text, label = "copiar tp") => `<button class="btn tiny" type="button" data-copy="${esc(text)}" title="${esc(text)}">${label}</button>`;

/** One listener for every copy button, also those drawn later. */
document.addEventListener("click", async (e) => {
  const b = e.target.closest?.("[data-copy]");
  if (!b) return;
  e.preventDefault();
  e.stopPropagation();
  const label = b.dataset.label ||= b.textContent;
  try { await navigator.clipboard.writeText(b.dataset.copy); b.textContent = "copiado!"; } catch { prompt("Copie:", b.dataset.copy); }
  setTimeout(() => { b.textContent = label; }, 1400);
});

/**
 * Sortable table with a filter box. columns: { label, num?, value(row) for sorting and filtering, html?(row) }.
 * opt: { sort: column index, limit, filter: initial text, search: placeholder ("" = no box), onRow(row), empty }.
 */
export function table(el, columns, rows, opt = {}) {
  let sort = opt.sort ?? columns.findIndex((c) => c.num), down = true, text = opt.filter || "", limit = opt.limit || 25;
  if (!rows.length) { el.innerHTML = empty(opt.empty || "Nada medido nesta gravação."); return; }
  const search = opt.search !== "" && rows.length > 8;
  el.innerHTML = `${search ? `<input class="search" type="search" placeholder="${esc(opt.search || "Filtrar…")}" aria-label="Filtrar tabela" value="${esc(text)}">` : ""}
    <div class="scroll"><table><thead><tr>${columns.map((c, i) => `<th class="${c.num ? "num" : ""}"><button type="button" data-i="${i}">${c.label}<span></span></button></th>`).join("")}</tr></thead><tbody></tbody></table></div><div class="table-foot muted small"></div>`;
  const body = el.querySelector("tbody"), foot = el.querySelector(".table-foot");
  const plain = (v) => (typeof v === "number" ? v : String(v ?? ""));
  function draw() {
    const q = text.trim().toLowerCase();
    let list = q ? rows.filter((r) => columns.some((c) => !c.num && plain(c.value(r)).toLowerCase().includes(q))) : rows;
    if (sort >= 0) {
      const c = columns[sort];
      list = [...list].sort((a, b) => { const x = plain(c.value(a)), y = plain(c.value(b)); const d = typeof x === "number" ? x - y : String(x).localeCompare(String(y), "pt-BR"); return down ? -d : d; });
    }
    const shown = list.slice(0, limit);
    body.innerHTML = shown.map((r, i) => `<tr data-r="${i}" class="${opt.onRow ? "link" : ""}">${columns.map((c) => `<td class="${c.num ? "num" : ""} ${c.cls || ""}">${c.html ? c.html(r) : c.num ? fmt(c.value(r), 1) : esc(c.value(r))}</td>`).join("")}</tr>`).join("")
      || `<tr><td class="muted" colspan="${columns.length}">Nada com “${esc(text)}”.</td></tr>`;
    el.querySelectorAll("th button").forEach((b, i) => { b.querySelector("span").textContent = i === sort ? (down ? " ▾" : " ▴") : ""; });
    foot.innerHTML = list.length > limit ? `Mostrando ${fmt(limit, 0)} de ${fmt(list.length, 0)}. <button class="btn tiny" type="button">mostrar mais</button>` : "";
    foot.querySelector("button")?.addEventListener("click", () => { limit *= 4; draw(); });
    if (opt.onRow) body.querySelectorAll("tr[data-r]").forEach((tr) => tr.addEventListener("click", () => opt.onRow(shown[+tr.dataset.r])));
  }
  el.querySelector(".search")?.addEventListener("input", (e) => { text = e.target.value; draw(); });
  el.querySelectorAll("th button").forEach((b) => b.addEventListener("click", () => { const i = +b.dataset.i; if (i === sort) down = !down; else { sort = i; down = !!columns[i].num; } draw(); }));
  draw();
}

/** Buttons where one is chosen; calls back with its value. */
export function segments(el, options, value, change) {
  el.innerHTML = `<div class="seg">${options.map(([v, label]) => `<button type="button" data-v="${esc(v)}" class="${v === value ? "on" : ""}">${label}</button>`).join("")}</div>`;
  el.querySelectorAll("button").forEach((b) => b.addEventListener("click", () => {
    el.querySelectorAll("button").forEach((x) => x.classList.toggle("on", x === b));
    change(b.dataset.v);
  }));
}
