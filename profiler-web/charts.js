// Charts without any library. Each function draws into an element that is already on the page.
import { esc, fmt, pct, css, dur } from "./util.js";

const $tip = document.getElementById("tip");
export const COLORS = ["--c1", "--c2", "--c3", "--c4", "--c5", "--c6", "--c7", "--c8"];
export const color = (i) => css(COLORS[i % COLORS.length]);
export function showTip(e, html) {
  $tip.innerHTML = html;
  $tip.hidden = false;
  $tip.style.left = Math.max(4, Math.min(innerWidth - $tip.offsetWidth - 8, e.clientX + 14)) + "px";
  $tip.style.top = Math.min(innerHeight - $tip.offsetHeight - 8, e.clientY + 14) + "px";
}
export const hideTip = () => { $tip.hidden = true; };
/** Tooltips of marks inside el: every element with data-tip. */
function tips(el) {
  el.addEventListener("pointermove", (e) => { const t = e.target.closest("[data-tip]"); if (t) showTip(e, t.dataset.tip); else hideTip(); });
  el.addEventListener("pointerleave", hideTip);
}

// ---------------------------------------------------------------- lines
const groups = new Map(); // charts of one group move their cursor together
export function resetGroups() { groups.clear(); }

/**
 * Line chart. x in seconds; series: { name, values, color }. opt: unit, format, min, max, threshold, low (keep the
 * lowest value of each pixel), area, marks [{x, label, color, href}], xfmt, group.
 */
export function line(el, x, series, opt = {}) {
  if (!x.length) { el.innerHTML = `<p class="muted none">Sem dados neste intervalo.</p>`; return; }
  el.innerHTML = `<svg class="chart" preserveAspectRatio="none"${opt.height ? ` style="height:${opt.height}px"` : ""}></svg>${series.length > 1 || opt.legend ? `<div class="legend">${series.map((s) => `<span style="--c:${s.color}">${esc(s.name)}</span>`).join("")}</div>` : ""}`;
  drawLine(el.querySelector("svg"), x, series, opt);
}

export function drawLine(svg, x, series, opt = {}) {
  if (!svg || !x.length) return;
  const W = svg.clientWidth || 600, H = svg.clientHeight || 220, L = 52, R = 10, T = 10, B = 22;
  svg.setAttribute("viewBox", `0 0 ${W} ${H}`);
  const xfmt = opt.xfmt || ((v) => dur(v * 1000));
  const all = series.flatMap((s) => s.values).filter((v) => v != null);
  const low = all.reduce((a, b) => Math.min(a, b), 0), high = all.reduce((a, b) => Math.max(a, b), opt.threshold ?? 0);
  const min = opt.min ?? low, max = opt.max ?? Math.max(1e-9, high) * 1.08;
  const x0 = x[0], x1 = x[x.length - 1];
  const sx = (v) => L + ((v - x0) / Math.max(1e-9, x1 - x0)) * (W - L - R);
  const sy = (v) => T + (1 - (v - min) / Math.max(1e-9, max - min)) * (H - T - B);
  const f = opt.format || ((v) => fmt(v, v < 10 ? 1 : 0) + (opt.unit || ""));
  let out = `<g class="grid">`;
  for (let k = 0; k <= 4; k++) {
    const v = min + ((max - min) * k) / 4, y = sy(v);
    out += `<line x1="${L}" x2="${W - R}" y1="${y}" y2="${y}"/><text x="${L - 6}" y="${y + 4}" text-anchor="end">${esc(f(v))}</text>`;
  }
  out += `</g><text x="${L}" y="${H - 4}">${esc(xfmt(x0))}</text><text x="${W - R}" y="${H - 4}" text-anchor="end">${esc(xfmt(x1))}</text>`;
  if (opt.threshold != null) out += `<line x1="${L}" x2="${W - R}" y1="${sy(opt.threshold)}" y2="${sy(opt.threshold)}" stroke="${css("--danger")}" stroke-dasharray="4 4" opacity=".7"/>`;
  for (const m of opt.marks || []) {
    if (m.x < x0 || m.x > x1) continue;
    out += `<line x1="${sx(m.x)}" x2="${sx(m.x)}" y1="${T}" y2="${H - B}" stroke="${m.color || css("--warn")}" stroke-width="${m.href ? 3 : 1}" opacity="${m.href ? 0.45 : 0.35}"/>`;
  }
  for (const s of series) {
    const step = Math.max(1, Math.floor(x.length / (W - L - R)));
    let d = "", pen = false, first = null, last = null;
    for (let k = 0; k < x.length; k += step) {
      let v = null; // keep the extreme of each pixel; null = gap in the line
      for (let j = k; j < Math.min(x.length, k + step); j++) if (s.values[j] != null) v = v == null ? s.values[j] : opt.low ? Math.min(v, s.values[j]) : Math.max(v, s.values[j]);
      if (v == null) { pen = false; continue; }
      const p = sx(x[k]).toFixed(1) + " " + sy(Math.max(min, Math.min(v, max))).toFixed(1);
      d += pen ? "L" + p : `M${p}L${p}`;
      first ??= sx(x[k]); last = sx(x[k]);
      pen = true;
    }
    if (opt.area && first != null && !d.slice(1).includes("M")) out += `<path d="${d}L${last} ${sy(min)}L${first} ${sy(min)}Z" fill="${s.color}" opacity=".14"/>`;
    out += `<path d="${d}" fill="none" stroke="${s.color}" stroke-width="1.8" stroke-linejoin="round" stroke-linecap="round"/>`;
  }
  out += `<line class="cursor" x1="0" x2="0" y1="${T}" y2="${H - B}" stroke="${css("--text")}" opacity="0"/>`;
  svg.innerHTML = out;
  const cursor = svg.querySelector(".cursor");
  const self = {
    at(v) { // shows the cursor at a moment, or hides it
      if (v == null || v < x0 || v > x1) { cursor.setAttribute("opacity", "0"); return; }
      cursor.setAttribute("x1", sx(v)); cursor.setAttribute("x2", sx(v)); cursor.setAttribute("opacity", ".55");
    },
  };
  if (opt.group) { if (!groups.has(opt.group)) groups.set(opt.group, new Set()); groups.get(opt.group).add(self); }
  const others = (v) => (opt.group ? groups.get(opt.group).forEach((c) => c.at(v)) : self.at(v));
  let marks = [];
  svg.onpointermove = (e) => {
    const rect = svg.getBoundingClientRect();
    const px = ((e.clientX - rect.left) / rect.width) * W;
    const want = x0 + ((px - L) / (W - L - R)) * (x1 - x0);
    let a = 0, b = x.length - 1;
    while (a < b) { const m = (a + b) >> 1; if (x[m] < want) a = m + 1; else b = m; }
    if (a > 0 && want - x[a - 1] < x[a] - want) a--;
    others(x[a]);
    marks = (opt.marks || []).filter((m) => Math.abs(m.x - x[a]) < Math.max(1, (x1 - x0) / 200));
    svg.style.cursor = marks.some((m) => m.href) ? "pointer" : "";
    showTip(e, `<b>${esc(xfmt(x[a]))}</b>` + series.map((s) => `<div><span style="color:${s.color}">●</span> ${esc(s.name)}: <b>${s.values[a] == null ? "sem dados" : esc(f(s.values[a]))}</b></div>`).join("")
      + marks.slice(0, 4).map((m) => `<div class="muted">${esc(m.label)}${m.href ? " · clique para abrir" : ""}</div>`).join(""));
  };
  svg.onclick = () => { const m = marks.find((v) => v.href); if (m) location.hash = m.href; };
  svg.onpointerleave = () => { hideTip(); others(null); };
}

// ---------------------------------------------------------------- parts of a whole
/** Donut with its legend. items: { label, value, color?, href? }; small ones are joined into "outros". */
export function donut(el, items, { format = (v) => fmt(v), center = "", note = "", max = 7 } = {}) {
  const list = items.filter((i) => i.value > 0).sort((a, b) => b.value - a.value);
  const total = list.reduce((a, i) => a + i.value, 0);
  if (!total) { el.innerHTML = `<p class="muted none">Nada medido.</p>`; return; }
  const shown = list.slice(0, max), rest = list.slice(max).reduce((a, i) => a + i.value, 0);
  if (rest) shown.push({ label: "outros", value: rest, color: css("--muted") });
  shown.forEach((i, k) => { i.paint = i.color || color(k); });
  const R = 70, C = 2 * Math.PI * R;
  let off = 0;
  const arcs = shown.map((i) => {
    const part = (i.value / total) * C, gap = shown.length > 1 ? Math.min(2, part / 3) : 0;
    const a = `<circle r="${R}" cx="90" cy="90" fill="none" stroke="${i.paint}" stroke-width="26" stroke-dasharray="${Math.max(0.5, part - gap)} ${C}" stroke-dashoffset="${-off}" transform="rotate(-90 90 90)" data-tip="${esc(`<b>${esc(i.label)}</b><div>${esc(format(i.value))} · ${pct(i.value / total)}</div>`)}"/>`;
    off += part;
    return a;
  }).join("");
  el.innerHTML = `<div class="donut"><svg viewBox="0 0 180 180" role="img" aria-label="${esc(shown.map((i) => `${i.label} ${pct(i.value / total, 0)}`).join(", "))}">${arcs}
      <text x="90" y="${note ? 88 : 95}" text-anchor="middle" class="big">${esc(center)}</text>${note ? `<text x="90" y="106" text-anchor="middle">${esc(note)}</text>` : ""}</svg>
    <ul>${shown.map((i) => `<li><i style="background:${i.paint}"></i>${i.href ? `<a href="${esc(i.href)}">${esc(i.label)}</a>` : `<span>${esc(i.label)}</span>`}<b>${esc(format(i.value))}</b><em>${pct(i.value / total, 0)}</em></li>`).join("")}</ul></div>`;
  tips(el);
}

/** Horizontal bars; with several parts they are stacked. items: { label, parts: [{name, value, color}], sub?, href?, tip? }. */
export function bars(el, items, { format = (v) => fmt(v), limit = 12, legend = null } = {}) {
  const list = items.map((i) => ({ ...i, total: i.parts.reduce((a, p) => a + p.value, 0) })).filter((i) => i.total > 0).sort((a, b) => b.total - a.total);
  if (!list.length) { el.innerHTML = `<p class="muted none">Nada medido nesta gravação.</p>`; return; }
  const top = list[0].total;
  el.innerHTML = `${legend ? `<div class="legend">${legend.map((l) => `<span style="--c:${l.color}">${esc(l.name)}</span>`).join("")}</div>` : ""}<div class="bars">${list.slice(0, limit).map((i) => {
    const tip = `<b>${esc(i.label)}</b>${i.parts.filter((p) => p.value > 0).map((p) => `<div>${p.name ? esc(p.name) + ": " : ""}${esc(format(p.value))}</div>`).join("")}${i.tip ? `<div class="muted">${esc(i.tip)}</div>` : ""}`;
    const tag = i.href ? "a" : "div";
    return `<${tag} class="hbar"${i.href ? ` href="${esc(i.href)}"` : ""} data-tip="${esc(tip)}"><span class="hl">${esc(i.label)}${i.sub ? ` <small>${esc(i.sub)}</small>` : ""}</span>
      <span class="ht">${i.parts.filter((p) => p.value > 0).map((p) => `<i style="width:${(p.value / top) * 100}%;background:${p.color || color(0)}"></i>`).join("")}</span><span class="hv">${esc(format(i.total))}</span></${tag}>`;
  }).join("")}</div>${list.length > limit ? `<p class="muted small">e mais ${fmt(list.length - limit, 0)}</p>` : ""}`;
  tips(el);
}

/** Squares sized by value (squarified). items: { label, value, color?, tip?, href? }. */
export function treemap(el, items, { format = (v) => fmt(v), height = 300 } = {}) {
  const list = items.filter((i) => i.value > 0).sort((a, b) => b.value - a.value).slice(0, 60);
  const total = list.reduce((a, i) => a + i.value, 0);
  if (!total) { el.innerHTML = `<p class="muted none">Nada medido.</p>`; return; }
  const W = el.clientWidth || 600, H = height;
  let x = 0, y = 0, w = W, h = H, rest = total, out = "", k = 0;
  while (k < list.length) {
    const side = Math.min(w, h), area = (w * h) / rest;
    let row = [], best = Infinity;
    while (k < list.length) {
      const next = [...row, list[k]], s = next.reduce((a, i) => a + i.value, 0) * area, thick = s / side;
      const worst = Math.max(...next.map((i) => { const len = (i.value * area) / thick; return Math.max(len / thick, thick / len); }));
      if (worst > best) break;
      best = worst; row = next; k++;
    }
    const value = row.reduce((a, i) => a + i.value, 0), thick = (value * area) / side;
    let p = 0;
    for (const i of row) {
      const len = (i.value * area) / thick, [bx, by, bw, bh] = w >= h ? [x, y + p, thick, len] : [x + p, y, len, thick];
      p += len;
      const index = list.indexOf(i);
      out += `<a class="cell" ${i.href ? `href="${esc(i.href)}"` : ""} style="left:${bx}px;top:${by}px;width:${Math.max(0, bw - 2)}px;height:${Math.max(0, bh - 2)}px;background:${i.color || color(index)}" data-tip="${esc(`<b>${esc(i.label)}</b><div>${esc(format(i.value))} · ${pct(i.value / total)}</div>${i.tip ? `<div class="muted">${esc(i.tip)}</div>` : ""}`)}">${bw > 46 && bh > 22 ? `<b>${esc(i.label)}</b>${bh > 38 ? `<span>${esc(format(i.value))}</span>` : ""}` : ""}</a>`;
    }
    rest -= value;
    if (w >= h) { x += thick; w -= thick; } else { y += thick; h -= thick; }
  }
  el.innerHTML = `<div class="treemap" style="height:${H}px">${out}</div>`;
  tips(el);
}

/** Vertical bars for counts. items: { label, value, color?, tip? }. */
export function columns(el, items, { format = (v) => fmt(v, 0), height = 190 } = {}) {
  const top = items.reduce((a, i) => Math.max(a, i.value), 0) || 1;
  el.innerHTML = `<div class="cols" style="height:${height}px">${items.map((i) => `<div data-tip="${esc(`<b>${esc(i.name || i.label)}</b><div>${esc(format(i.value))}</div>${i.tip ? `<div class="muted">${esc(i.tip)}</div>` : ""}`)}"><i style="height:${i.value ? Math.max(1.5, (i.value / top) * 100) : 0}%;background:${i.color || color(3)}"></i><span>${esc(i.label)}</span></div>`).join("")}</div>`;
  tips(el);
}

/** Dots over time, height on a log scale. points: { x, y, color, label, href }. */
export function scatter(el, points, { x1, threshold, format, height = 240 } = {}) {
  if (!points.length) { el.innerHTML = `<p class="muted none">Nenhum ponto.</p>`; return; }
  const W = el.clientWidth || 600, H = height, L = 60, R = 12, T = 10, B = 22;
  const lo = Math.log10(Math.max(1, Math.min(threshold ?? Infinity, ...points.map((p) => p.y)) * 0.8)), hi = Math.log10(points.reduce((a, p) => Math.max(a, p.y), 1) * 1.15);
  const sx = (v) => L + (v / Math.max(1e-9, x1)) * (W - L - R), sy = (v) => T + (1 - (Math.log10(Math.max(1, v)) - lo) / Math.max(1e-9, hi - lo)) * (H - T - B);
  const ticks = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 30000, 60000].filter((v) => Math.log10(v) >= lo && Math.log10(v) <= hi);
  el.innerHTML = `<svg class="chart" viewBox="0 0 ${W} ${H}" style="height:${H}px"><g class="grid">${ticks.map((v) => `<line x1="${L}" x2="${W - R}" y1="${sy(v)}" y2="${sy(v)}"/><text x="${L - 6}" y="${sy(v) + 4}" text-anchor="end">${esc(format(v))}</text>`).join("")}</g>
    <text x="${L}" y="${H - 4}">0 s</text><text x="${W - R}" y="${H - 4}" text-anchor="end">${esc(dur(x1 * 1000))}</text>
    ${points.map((p) => `<a ${p.href ? `href="${esc(p.href)}"` : ""}><circle cx="${sx(p.x)}" cy="${sy(p.y)}" r="5" fill="${p.color}" fill-opacity=".75" stroke="${p.color}" data-tip="${esc(p.label)}"/></a>`).join("")}</svg>`;
  tips(el);
}
