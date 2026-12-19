// Memory analysis report: live objects counted twice, and who holds the ones created in between.
import { esc, fmt, pct, bytes, dur, css, level, idDate, card, stat, pill, empty, table } from "./util.js";
import { bars } from "./charts.js";
import { diagnoseMemory } from "./diagnose.js";
import { className, download } from "./report.js";

const $ = (id) => document.getElementById(id);
const delta = (v, show) => `<span class="${v > 0 ? "up" : v < 0 ? "down" : "muted"}">${v > 0 ? "+" : v < 0 ? "−" : ""}${show(Math.abs(v))}</span>`;

/** "com.x.Holder.field" -> Holder . field, marking what belongs to the plugin. */
function step(text, plugin, owners) {
  const array = text.endsWith("[]") && text.startsWith("["), i = text.lastIndexOf(".");
  if (array) return `<li class="dim"><span>lista interna</span></li>`;
  const cls = text.endsWith("[]") ? text.slice(0, -2) : text.slice(0, i), field = text.endsWith("[]") ? "" : text.slice(i + 1), mine = owners.get(cls) === plugin && plugin;
  return `<li class="${mine ? "mine" : /^(java|jdk)\./.test(cls) ? "dim" : ""}" title="${esc(text)}"><span>${esc(className(cls))}</span>${field ? `<b>.${esc(field)}</b>` : ""}</li>`;
}

export function renderMemory($app, r) {
  const m = r.memory, [i0, b0, i1, b1] = m.total, findings = diagnoseMemory(r), max = r.system.maxHeap;
  const owners = new Map(m.classes.filter((c) => c[1]).map((c) => [c[0], c[1]]));
  for (const h of m.holders) if (h.plugin) for (const s of h.chain) { const main = r.plugins.find((p) => p.name === h.plugin)?.main || "", pkg = main.slice(0, main.lastIndexOf(".") + 1); if (pkg && s.startsWith(pkg)) owners.set(s.slice(0, s.lastIndexOf(".")), h.plugin); }
  const icon = { bad: "!", warn: "!", info: "i", good: "✓" };
  $app.innerHTML = `<div class="report-head"><div><div class="muted small">Análise de memória</div><div class="rtitle">${idDate(r.id).toLocaleString("pt-BR")} · ${m.minutes} min</div></div><button class="btn" id="export" type="button">Exportar</button></div>
    <div class="stack"><div class="grid g4">${stat("Memória viva no fim", bytes(b1), `${pct(b1 / max, 0)} de ${bytes(max)}, já sem lixo`, level(b1 / max, 0.6, 0.8))}${stat("Mudança", `${b1 >= b0 ? "+" : "−"}${bytes(Math.abs(b1 - b0))}`, `em ${m.minutes} min`, level((b1 - b0) / max, 0.02, 0.05))}${stat("Objetos vivos", fmt(i1 / 1e6, 1) + " mi", `${i1 >= i0 ? "+" : "−"}${fmt(Math.abs(i1 - i0), 0)}`)}${stat("Pausas da análise", m.pausesMs.map((v) => fmt(v, 0)).join(" e ") + " ms", "no começo e no fim")}</div>
      <div class="findings">${findings.map((f) => `<div class="finding ${f.level}"><span class="dot" aria-hidden="true">${icon[f.level]}</span><div><div class="ftitle">${esc(f.title)}</div><div class="muted">${esc(f.evidence)}</div>${f.fix ? `<div class="fix">${f.fix}</div>` : ""}</div></div>`).join("")}</div>
      ${card("Quem segura os objetos novos", `<div id="m-holders"></div>`, "criados durante a análise e ainda vivos no fim")}
      <div class="grid g2">${card("Objetos por plugin", `<div id="m-plugins"></div>`, "só as classes do plugin; textos e listas dele não entram")}${card("O que mais cresceu", `<div id="m-growth"></div>`, "diferença entre as duas contagens")}</div>
      ${card("Todas as classes", `<div id="m-classes"></div>`, "ordene por qualquer coluna")}</div>`;
  $("export").addEventListener("click", () => download(r));
  const held = m.holders.filter((h) => h.chain.length || h.plugin);
  $("m-holders").innerHTML = held.length ? held.slice(0, 20).map((h) => `<div class="holder">${h.plugin ? pill(h.plugin, "warn") : pill("servidor")} <b>${esc(className(h.type))}</b> <span class="muted small">${h.samples} ${h.samples === 1 ? "amostra" : "amostras"}${h.ageMs ? ` · viva há até ${dur(h.ageMs)}` : ""}</span>
    <ol class="chain">${h.chain.map((s) => step(s, h.plugin, owners)).join("") || `<li class="dim"><span>caminho não encontrado a tempo</span></li>`}</ol>${h.allocation.length ? `<details><summary class="muted small">onde foi criado</summary><div class="mono small">${h.allocation.map(esc).join("<br>")}</div></details>` : ""}</div>`).join("") + `<p class="muted small">Leia da esquerda para a direita: o objeto fica preso em um campo, que está em outro objeto, até algo que nunca é descartado. Em destaque, o que pertence ao plugin.</p>`
    : empty("Nenhum objeto novo ficou preso por tempo suficiente para ser amostrado. Para vazamentos lentos, rode uma análise mais longa.");
  bars($("m-plugins"), Object.entries(m.byPlugin).map(([label, v]) => ({ label, sub: `${fmt(v[2], 0)} objetos${v[2] !== v[0] ? ` (${v[2] > v[0] ? "+" : "−"}${fmt(Math.abs(v[2] - v[0]), 0)})` : ""}`, parts: [{ value: v[3], color: css("--c1") }] })), { format: bytes });
  bars($("m-growth"), m.classes.filter((c) => c[5] > c[3] && !c[0].includes("FillerElement") && !c[0].includes("MemoryAnalyzer")).map((c) => ({ label: className(c[0]), sub: c[1] || "", parts: [{ value: c[5] - c[3], color: css(c[1] ? "--c2" : "--c4") }], tip: `${c[0]}: +${fmt(c[4] - c[2], 0)} objetos` })), { format: (v) => "+" + bytes(v) });
  table($("m-classes"), [{ label: "Classe", value: (c) => c[0], html: (c) => `<b>${esc(className(c[0]))}</b> <small class="muted mono">${esc(c[0])}</small>`, cls: "name" }, { label: "Plugin", value: (c) => c[1] || "", html: (c) => (c[1] ? pill(c[1], "warn") : "") }, { label: "Objetos", num: 1, value: (c) => c[4], html: (c) => fmt(c[4], 0) }, { label: "Tamanho", num: 1, value: (c) => c[5], html: (c) => bytes(c[5]) },
    { label: "Objetos a mais", num: 1, value: (c) => c[4] - c[2], html: (c) => delta(c[4] - c[2], (v) => fmt(v, 0)) }, { label: "Cresceu", num: 1, value: (c) => c[5] - c[3], html: (c) => delta(c[5] - c[3], bytes) }], m.classes, { sort: 3, search: "Filtrar classe ou plugin…" });
}
