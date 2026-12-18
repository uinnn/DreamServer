// The CPU tab: by subject, call tree and hot methods, for a stretch of time, one plugin, or against another recording.
import { esc, fmt, pct, avg, sum, peak, ms, css, idDate, isMemory, splitFrame, column, card, bar, pill, empty, table, segments } from "./util.js";
import { line, donut, bars } from "./charts.js";
import { timeByOwner, childrenOf, ownerResolver, pluginsOf, onlyPlugin, between, hasMoments } from "./stacks.js";
import { openBars } from "./bars.js";
import { bySubject } from "./explain.js";
import { explainMethod, explainSubject, closeExplain } from "./explain-panel.js";
import { authorPanel } from "./author.js";
import { api, report as load } from "./net.js";

const $ = (id) => document.getElementById(id);
const SERVER = "Server thread";
const methodName = (name) => (/(^|\.)0x/.test(name) ? "função interna (lambda)" : splitFrame(name)[1]);

export function renderCpu(el, r, o) {
  if (!r.threads.length) { el.innerHTML = empty("Sem amostras de CPU."); return; }
  const all = sum(r.threads.map((x) => x.samples)), server = r.threads.find((x) => x.name === SERVER), owner = ownerResolver(r);
  const end = Math.max(1, Math.ceil(r.meta.durationMs / 1000)), moments = r.threads.some(hasMoments);
  el.innerHTML = `<div class="tools"><label class="field">Thread <select id="u-thread">${r.threads.map((th, i) => `<option value="${i}"${th === server ? " selected" : ""}>${esc(th.name)} · ${fmt(th.samples, 0)} amostras</option>`).join("")}</select></label>
      <label class="field">Plugin <select id="u-plugin"></select></label><button class="btn" type="button" id="u-author" hidden>Copiar para o autor</button>
      <label class="field">Comparar com <select id="u-other"><option value="">nenhuma</option></select></label></div>
    ${card("Trecho de tempo", moments ? `<div class="brush" id="u-time"></div><div class="tools"><label class="field">De <input type="number" id="u-from" min="0" max="${end}"> s</label><label class="field">até <input type="number" id="u-to" min="0" max="${end}"> s</label>
      <button class="btn tiny" type="button" id="u-worst">Pior momento</button><button class="btn tiny" type="button" id="u-all">Tudo</button></div>` : `<p class="muted none">Esta gravação não guarda o momento de cada amostra. Grave outra com a versão atual do servidor para escolher um trecho.</p>`, moments ? "arraste no gráfico para escolher" : "")}
    <div class="muted small" id="u-note" role="status"></div>
    <div id="u-compare" hidden></div>
    ${card("Para onde vai a CPU", `<div id="u-bars"></div>`, "clique para abrir; ? explica")}
    ${treeCard("u-tree", `<label><input type="checkbox" id="u-steps"> mostrar todos os passos</label>`)}
    ${card("Métodos mais pesados", `<div id="u-hot"></div>`, "onde a CPU realmente estava · clique para entender")}
    <div class="grid g2">${card("Quem usa a thread principal", `<div id="u-owners"></div>`, "por componente, na gravação inteira")}${card("Threads", `<div id="u-threads"></div>`, fmt(all, 0) + " amostras")}</div>`;
  const select = $("u-thread"), plugin = $("u-plugin"), other = $("u-other");
  let range = null, whole = server || r.threads[0], th = whole, second = null, secondId = "", want = o.filter || "";

  const draw = () => {
    closeExplain();
    const picked = r.threads[+select.value];
    whole = range && hasMoments(picked) ? between(picked, range[0], range[1]) : picked;
    const list = pluginsOf(r, whole).filter(([, v]) => v > 0);
    plugin.innerHTML = `<option value="">${list.length ? "todos" : "nenhum apareceu aqui"}</option>${list.map(([name, v]) => `<option value="${esc(name)}">${esc(name)} · ${pct(v / (whole.total[0] || 1), 2)}</option>`).join("")}`;
    plugin.disabled = !list.length;
    plugin.value = list.some(([name]) => name === want) ? want : "";
    th = plugin.value ? onlyPlugin(r, whole, plugin.value) : whole;
    const base = whole.total[0] || 1;
    $("u-author").hidden = !plugin.value;
    $("u-note").textContent = [range ? `Só de ${range[0]} a ${range[1]} s: ${fmt(whole.total[0], 0)} amostras${whole.total[0] < 100 ? ", poucas para confiar nas porcentagens pequenas" : ""}.` : "", plugin.value ? `Só o que passa por ${plugin.value}: ${pct(th.total[0] / base, 2)} da thread. As porcentagens são da thread inteira.` : "", want && !plugin.value ? `${want} não usou CPU aqui.` : ""].filter(Boolean).join(" ");
    subjectBars($("u-bars"), r, th, 1);
    renderTree($("u-tree"), r, th, $("u-steps").checked);
    const self = new Map();
    for (let i = 1; i < th.frame.length; i++) if (th.self[i]) self.set(th.frame[i], (self.get(th.frame[i]) || 0) + th.self[i]);
    const top = peak([...self.values()]);
    table($("u-hot"), [{ label: "Método", value: (x) => r.frames[x[0]], html: (x) => { const [p, n] = splitFrame(r.frames[x[0]]); return `<span class="muted">${esc(p)}</span>${esc(n)}`; }, cls: "mono name" }, { label: "De quem é", value: (x) => owner(x[0]).name, html: (x) => { const w = owner(x[0]); return w.plugin ? pill(w.name, "warn") : `<span class="muted">${esc(w.name)}</span>`; } },
      { label: "Parte da thread", num: 1, value: (x) => x[1], html: (x) => `<b>${pct(x[1] / base, x[1] / base < 0.01 ? 2 : 1)}</b>` }, { label: "", value: () => "", cls: "barcell", html: (x) => bar(x[1] / top) }], [...self], { sort: 2, limit: 25, search: "Filtrar método…", onRow: (x) => explainMethod(r, th, x[0]), empty: "Nenhuma amostra." });
    drawCompare();
  };

  const drawCompare = () => {
    const box = $("u-compare");
    box.hidden = !secondId;
    if (!secondId) return;
    if (!second) { box.innerHTML = card("O que mudou", empty("Carregando a outra gravação…")); return; }
    const match = second.threads.find((x) => x.name === whole.name);
    if (!match) { box.innerHTML = card("O que mudou", empty(`A outra gravação não tem a thread ${esc(whole.name)}.`)); return; }
    const mine = { r, th, whole, range, ms: tickMs(r, range) }, theirs = { r: second, th: plugin.value ? onlyPlugin(second, match, plugin.value) : match, whole: match, ms: tickMs(second, null) };
    compareCard(box, r.meta.start > second.meta.start ? [theirs, mine] : [mine, theirs], range, plugin.value);
  };

  // ---- stretch of time
  if (moments) {
    const chart = $("u-time"), x = column(r, "t");
    line(chart, x, [{ name: "pior do segundo", values: column(r, "msptMax"), color: css("--c2") }], { unit: " ms", height: 130, threshold: 50, area: true, max: Math.max(60, Math.min(peak(column(r, "msptMax")) * 1.08, (r.ticks.percentiles.p99 / 1000) * 4)) });
    const mark = document.createElement("i");
    mark.hidden = true;
    chart.append(mark);
    // same margins as drawLine: 52 left, 10 right
    const second0 = x[0] || 0, span = Math.max(1e-9, (x[x.length - 1] || end) - second0), width = () => Math.max(1, chart.clientWidth - 62);
    const toSecond = (e) => Math.max(0, Math.min(end, second0 + ((e.clientX - chart.getBoundingClientRect().left - 52) / width()) * span));
    const paint = (from, to) => { const px = (s) => Math.max(0, Math.min(width(), ((s - second0) / span) * width())); mark.hidden = false; mark.style.left = 52 + px(from) + "px"; mark.style.width = Math.max(2, px(to) - px(from)) + "px"; };
    const set = (from, to) => {
      range = from == null ? null : [Math.max(0, Math.floor(Math.min(from, to))), Math.min(end, Math.ceil(Math.max(from, to)))];
      if (range && range[1] <= range[0]) { if (range[0] >= end) range[0] = end - 1; range[1] = range[0] + 1; }
      $("u-from").value = range ? range[0] : 0; $("u-to").value = range ? range[1] : end;
      if (range) paint(...range); else mark.hidden = true;
      draw();
    };
    let start = null;
    chart.addEventListener("pointerdown", (e) => { if (e.button) return; start = toSecond(e); chart.setPointerCapture(e.pointerId); });
    chart.addEventListener("pointermove", (e) => { if (start != null) { const now = toSecond(e); paint(Math.min(start, now), Math.max(start, now)); } });
    chart.addEventListener("pointerup", (e) => { if (start == null) return; const now = toSecond(e), from = start; start = null; if (Math.abs(now - from) < span / 150) set(now - 5, now + 5); else set(from, now); });
    chart.addEventListener("pointercancel", () => { start = null; if (range) paint(...range); else mark.hidden = true; });
    for (const id of ["u-from", "u-to"]) $(id).addEventListener("change", () => set(+$("u-from").value, +$("u-to").value));
    $("u-all").addEventListener("click", () => set(null));
    $("u-worst").addEventListener("click", () => { const worst = column(r, "msptMax"), at = x[worst.indexOf(peak(worst))] || 0; set(at - 5, at + 5); });
    const asked = /^(\d+)-(\d+)$/.exec(o.item || "");
    if (asked) set(+asked[1], +asked[2]); else set(null);
  } else draw();

  // ---- controls
  select.addEventListener("change", draw);
  plugin.addEventListener("change", () => { want = plugin.value; draw(); });
  $("u-steps").addEventListener("change", () => renderTree($("u-tree"), r, th, $("u-steps").checked));
  $("u-author").addEventListener("click", () => authorPanel(r, th, plugin.value, { range, mspt: tickMs(r, range), server: whole.name === SERVER }));
  other.addEventListener("change", async () => {
    const id = secondId = other.value;
    second = null;
    drawCompare();
    if (!id) return;
    try { const got = await load(id); if (secondId === id && other.isConnected) { second = got; drawCompare(); } } catch (e) { if (secondId === id && other.isConnected) $("u-compare").innerHTML = card("O que mudou", empty(esc(e.message))); }
  });
  api("reports").then(({ reports }) => {
    if (!other.isConnected) return;
    other.insertAdjacentHTML("beforeend", reports.filter((x) => x.id !== r.id && !isMemory(x.id)).slice(0, 60).map((x) => `<option value="${esc(x.id)}">${idDate(x.id).toLocaleString("pt-BR")}${x.id.endsWith("-auto") ? " · caixa-preta" : ""}</option>`).join(""));
  }).catch(() => { other.disabled = true; });

  if (server) donut($("u-owners"), timeByOwner(r, server).map((x) => ({ label: x.name + (x.plugin ? " (plugin)" : ""), value: x.samples })), { format: (v) => pct(v / server.samples), center: fmt(server.samples, 0), note: "amostras" });
  bars($("u-threads"), r.threads.map((x) => ({ label: x.name, parts: [{ value: x.samples, color: css("--c4") }] })), { format: (v) => pct(v / Math.max(1, all)), limit: 18 });
}

/** Average time of a tick, of the whole recording or of a stretch. */
function tickMs(r, range) {
  if (!range) return r.ticks.avg / 1000;
  const t = column(r, "t"), v = column(r, "msptAvg").filter((_, i) => t[i] >= range[0] && t[i] - 1 < range[1]);
  return v.length ? avg(v) : r.ticks.avg / 1000;
}

// ---------------------------------------------------------------- against another recording
/**
 * sides: [before, after]. The main thread is shown in ms per tick (share of the samples x tick time), so a lighter tick
 * does not make everything else look heavier. A change smaller than the sampling error is called noise.
 */
function compareCard(box, [a, b], range, plugin) {
  const server = a.whole.name === SERVER, unit = (side) => (server ? side.ms : 100) / Math.max(1, side.whole.total[0]);
  const show = (v) => (server ? ms(v) : fmt(v, 1) + "%"), signed = (v) => (v > 0 ? "+" : "−") + show(Math.abs(v));
  const subjects = (s) => new Map(bySubject(s.r, s.th).flatMap((x) => x.subjects.map((y) => [y.subject.name, y.value])));
  const methods = (s) => { const m = new Map(); for (let i = 1; i < s.th.frame.length; i++) if (s.th.self[i]) { const n = s.r.frames[s.th.frame[i]]; if (!/(^|\.)0x/.test(n)) m.set(n, (m.get(n) || 0) + s.th.self[i]); } return m; };
  const merge = (read) => { const x = read(a), y = read(b); return [...new Set([...x.keys(), ...y.keys()])].map((name) => { const i = x.get(name) || 0, j = y.get(name) || 0, before = i * unit(a), after = j * unit(b), diff = after - before; return { name, before, after, diff, sure: Math.abs(diff) > 2 * Math.sqrt(Math.max(1, i) * unit(a) ** 2 + Math.max(1, j) * unit(b) ** 2) }; }); };
  const before = a.th.total[0] * unit(a), after = b.th.total[0] * unit(b), change = before ? (after - before) / before : 0;
  const title = (s) => `${idDate(s.r.id).toLocaleString("pt-BR")}${s.range ? ` (${s.range[0]} a ${s.range[1]} s)` : ""}`;
  const entities = [a, b].map((s) => avg(column(s.r, "entities"))), players = [a, b].map((s) => avg(column(s.r, "players")));
  const load = [["entidades", entities], ["jogadores", players]].filter(([, [x, y]]) => Math.abs(y - x) > 0.15 * Math.max(1, x)).map(([n, [x, y]]) => `${n}: ${fmt(x, 0)} → ${fmt(y, 0)}`);
  box.innerHTML = card("O que mudou", `<p><b>${title(a)} → ${title(b)}</b>${plugin ? `, só ${esc(plugin)}` : ""}: de ${show(before)} para ${show(after)}${server ? " por tick" : ""}${server && before ? ` ${pill((change > 0 ? "+" : "") + pct(change), Math.abs(change) < 0.03 ? "" : change > 0 ? "bad" : "good")}` : ""}.
      ${load.length ? `<span class="catch">A carga também mudou (${load.join(", ")}), então parte da diferença vem daí.</span>` : ""}</p><div id="u-kind"></div><div id="u-diff"></div><p class="muted small">${server ? "Valores estimados: parte das amostras × tempo médio do tick. " : ""}“Ruído” = diferença pequena demais para o número de amostras.${range ? " O trecho escolhido vale só para a gravação aberta; a outra entra inteira." : ""}</p>`, "verde = ficou mais leve, vermelho = mais pesado");
  const list = (kind) => {
    const rows = merge(kind === "s" ? subjects : methods), top = peak(rows.map((x) => Math.abs(x.diff))) || 1;
    const side = (x, up) => `<span>${(x.diff > 0) === up && x.diff ? `<i style="width:${(Math.abs(x.diff) / top) * 100}%;background:${css(!x.sure ? "--muted" : up ? "--danger" : "--c3")}"></i>` : ""}</span>`;
    table($("u-diff"), [{ label: kind === "s" ? "Assunto" : "Método", value: (x) => x.name, html: (x) => (kind === "s" ? esc(x.name) : `<span class="mono" title="${esc(x.name)}">${esc(methodName(x.name))}</span>`), cls: "name" }, { label: "Antes", num: 1, value: (x) => x.before, html: (x) => show(x.before) }, { label: "Depois", num: 1, value: (x) => x.after, html: (x) => show(x.after) },
      { label: "Mudança", num: 1, value: (x) => (x.sure ? 1e6 : 0) + Math.abs(x.diff), html: (x) => (x.sure ? pill(signed(x.diff), x.diff > 0 ? "bad" : "good") : pill("ruído")) }, { label: "", value: () => "", cls: "barcell", html: (x) => `<div class="vs">${side(x, false)}${side(x, true)}</div>` }], rows, { sort: 3, limit: 15, search: "Filtrar…", empty: "Nenhuma amostra." });
  };
  segments($("u-kind"), [["s", "Por assunto"], ["m", "Por método"]], "s", list);
  list("s");
}

// ---------------------------------------------------------------- CPU by subject
/** Areas -> subjects -> methods. depth = how many levels of the heaviest one start open. */
export function subjectBars(el, r, th, open = 1) {
  openBars(el, bySubject(r, th).map((a) => ({ label: a.name, value: a.value, color: css(a.color), kids: a.subjects.map((s) => ({
    label: s.subject.name, title: s.subject.what, value: s.value, help: () => explainSubject(r, th, s),
    kids: () => [...s.methods].map(([frame, value]) => { const [pkg, name] = splitFrame(r.frames[frame]); return { label: /^0x/.test(name) ? "função interna (lambda)" : name, title: pkg + name, value, pick: () => explainMethod(r, th, frame) }; }),
  })) })), { total: th.base || th.total[0], open, none: "Nenhuma amostra." });
}
// ---------------------------------------------------------------- call tree
export const treeCard = (id, extra = "") => card("Árvore de chamadas", `<p class="muted small">Cada linha chamou as que estão dentro dela. <b>Total</b> inclui tudo o que ela chamou; <b>próprio</b> é só o que ela mesma fez. Clique em <b>?</b> para uma explicação.</p>
  <div class="tree"><div class="row head"><span>Método</span><span class="num">Total</span><span class="num">Próprio</span><span></span><span></span></div><div class="tree-body" id="${id}"></div></div>`, extra);
/** Calls that only pass the work on are joined into one line (first → … → last), unless every step is wanted. */
export function renderTree(el, r, th, steps = false) {
  if (!th?.frame || th.frame.length < 2) { el.innerHTML = empty("Sem amostras."); return; }
  const kids = childrenOf(th), total = Math.max(1, th.total[0]), all = th.base || total, part = (v) => pct(v / all, v / all < 0.01 ? 2 : 1);
  el.innerHTML = "";
  const frame = (n, pack = true) => { const [pkg, name] = splitFrame(r.frames[th.frame[n]] ?? ""); return /^0x/.test(name) ? `<i class="pkg">lambda</i>` : `${pack ? `<span class="pkg">${esc(pkg)}</span>` : ""}${esc(name)}`; };
  const add = (parent, start, depth) => {
    const chain = [start];
    let node = start;
    while (!steps && kids[node].length && th.total[kids[node][0]] >= 0.97 * th.total[node]) chain.push(node = kids[node][0]);
    const row = document.createElement("div"), box = document.createElement("div"), share = th.total[start] / total, self = chain.reduce((a, n) => a + th.self[n], 0);
    row.className = "row";
    row.innerHTML = `<div class="fn" style="padding-left:${depth * 16}px" title="${esc(chain.map((n) => r.frames[th.frame[n]]).join("\n"))}"><span class="tog">${kids[node].length ? "▸" : ""}</span>${frame(start)}${chain.length > 1 ? ` <span class="skip">${chain.length > 2 ? `→ ${chain.length - 2} ${chain.length === 3 ? "passo" : "passos"} →` : "→"}</span> ${frame(node, false)}` : ""}</div><b class="num">${part(th.total[start])}</b><span class="num muted">${self ? part(self) : ""}</span>${bar(share)}<button type="button" class="ohelp" aria-label="Explicar" title="Explicar">?</button>`;
    row.querySelector(".ohelp").addEventListener("click", (e) => { e.stopPropagation(); explainMethod(r, th, th.frame[node]); });
    parent.append(row, box);
    let open = false;
    const toggle = () => {
      open = !open; box.hidden = !open; row.querySelector(".tog").textContent = open ? "▾" : "▸";
      if (open && !box.childElementCount) for (const k of kids[node]) if (th.total[k] / total >= 0.001) add(box, k, depth + 1);
    };
    if (kids[node].length) { row.addEventListener("click", toggle); if (share >= 0.25 && depth < 40) toggle(); }
  };
  for (const k of kids[0]) if (th.total[k] / total >= 0.001) add(el, k, 0);
}
