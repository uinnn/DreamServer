// Modules tab: what plugins measure about themselves and what it means (ProfilerModule in the plugin API).
import { esc, fmt, pct, sum, ms, ns, level, card, stat, empty, table, splitFrame } from "./util.js";
import { color } from "./charts.js";
import { openBars } from "./bars.js";

const $ = (id) => document.getElementById(id);
const matches = (pattern, name) => (pattern.endsWith("*") ? name.startsWith(pattern.slice(0, -1)) : pattern === name);
/** The exact name wins over a pattern, and a longer pattern over a shorter one. */
const find = (list, name) => list.filter((e) => matches(e[0], name)).sort((a, b) => a[0].endsWith("*") - b[0].endsWith("*") || b[0].length - a[0].length)[0];

const stageOf = ([name, nanos, calls, max, kids], path = "") => {
  const s = { name, path: path ? `${path} › ${name}` : name, total: nanos / 1e6, calls, max: max / 1e6 };
  s.kids = kids.map((k) => stageOf(k, s.path));
  s.own = Math.max(0, s.total - sum(s.kids.map((k) => k.total)));
  return s;
};
const flat = (stages) => stages.flatMap((s) => [s, ...flat(s.kids)]);

/** CPU samples of every thread that pass through the code of the module: each one goes to the deepest part it is in. */
function cpuOf(r, parts) {
  const out = parts.map(([label]) => ({ label, samples: 0, methods: new Map() }));
  if (!parts.length) return { parts: out, total: 0 };
  const at = r.frames.map((f) => { let best = -1, size = 0; parts.forEach(([, codes], i) => { for (const c of codes) if (c.length > size && f.startsWith(c)) { best = i; size = c.length; } }); return best; });
  let total = 0;
  for (const t of r.threads) {
    total += t.samples;
    const part = new Int32Array(t.frame.length).fill(-1);
    for (let i = 1; i < t.frame.length; i++) { // a parent always comes before its children
      const own = at[t.frame[i]];
      part[i] = own >= 0 ? own : part[t.parent[i]] ?? -1;
      if (part[i] < 0 || !t.self[i]) continue;
      const p = out[part[i]], name = r.frames[t.frame[i]];
      p.samples += t.self[i];
      p.methods.set(name, (p.methods.get(name) || 0) + t.self[i]);
    }
  }
  return { parts: out.filter((p) => p.samples).sort((a, b) => b.samples - a.samples), total };
}

/** Reports of versions without modules have none. */
export function modulesOf(r) {
  return (r.moduleList ||= (r.modules || []).map((m) => {
    const stages = (m.stages || []).map((s) => stageOf(s)), counters = m.counters || [], count = m.per ? counters.find(([n]) => n === m.per[0])?.[1] || 0 : 0;
    return {
      ...m, stages, counters, all: flat(stages), exact: !!m.stages, count, unit: m.per?.[1],
      groups: (m.groups || []).map(([kind, rows]) => ({ kind, rows: rows.map(([name, nanos, calls, max]) => ({ name, total: nanos / 1e6, calls, max: max / 1e6 })).sort((a, b) => b.total - a.total) })),
      gauges: (m.gauges || []).map(([name, unit, avg, min, max, last]) => ({ name, unit, avg, min, max, last })),
      help: (name) => { const e = find(m.explain, name); return e && { meaning: e[1], normal: e[2], reduce: e[3], pattern: e[0].endsWith("*") && e[0] }; },
      cpuParts: cpuOf(r, m.cpu),
    };
  }));
}

/** The same stage under several others (a feature used by two steps) counts as one. */
function byName(m) {
  const out = new Map();
  for (const s of m.all) { const v = out.get(s.name) || { name: s.name, total: 0, own: 0, calls: 0, max: 0 }; v.total += s.total; v.own += s.own; v.calls += s.calls; v.max = Math.max(v.max, s.max); out.set(s.name, v); }
  return [...out.values()].filter((s) => s.calls).sort((a, b) => b.own - a.own);
}

/** Warnings for the diagnosis: limits the plugin set itself. */
export function moduleFindings(r) {
  return modulesOf(r).flatMap((m) => {
    if (m.failed) return [{ level: "info", title: `O módulo ${m.title} parou de medir`, evidence: `Ele deu erro durante a gravação, e o servidor o desligou.`, fix: `Veja o erro no log e mande ao autor do plugin ${esc(m.plugin)}.` }];
    const values = [...byName(m).map((s) => [s.name, s.total / s.calls, "ms", `${fmt(s.calls, 0)} vezes, pior ${ms(s.max)}`]), ...m.gauges.map((g) => [g.name, g.avg, g.unit, `pior ${fmt(g.max, 2)} ${g.unit}`])];
    return values.flatMap(([name, value, unit, more]) => {
      const limit = find(m.limits, name);
      return limit && value > limit[1] ? [{ level: value > limit[1] * 3 ? "bad" : "warn", title: `${m.title}: ${name} acima do limite do plugin`, evidence: `Média de ${fmt(value, 2)} ${unit}, limite de ${fmt(limit[1], 2)} ${unit} (${more}).`, fix: esc(limit[2]), link: `modules/${m.id}`, over: value / limit[1] }] : [];
    }).sort((a, b) => b.over - a.over).slice(0, 5);
  });
}

const helpText = (h) => (h ? `<p class="small">${esc(h.meaning)}${h.normal ? ` <b>Normal:</b> ${esc(h.normal)}.` : ""}${h.reduce ? ` <b>Para reduzir:</b> ${esc(h.reduce)}` : ""}</p>` : "");

export function renderModules(el, r, o) {
  const list = modulesOf(r);
  if (!list.length) { el.innerHTML = empty("Nenhum plugin registrou um módulo no Dream Profiler. Com um, ele mostra aqui as próprias medidas."); return; }
  const m = list.find((x) => x.id === o.item) || list[0], total = sum(m.stages.map((s) => s.total)), names = byName(m), heavy = names[0], each = (v) => (m.count ? `${ms(v / m.count)}/${m.unit}` : ms(v));
  const cpu = m.cpuParts, samples = sum(cpu.parts.map((p) => p.samples));
  // one text for many stages is shown once, above the table
  const patterns = [...new Map(names.map((s) => m.help(s.name)).filter((h) => h?.pattern).map((h) => [h.pattern, h])).values()].map((h) => helpText({ ...h, meaning: `${h.pattern === "*" ? "As outras" : h.pattern}: ${h.meaning}` })).join("");
  el.innerHTML = `${list.length > 1 ? `<div class="seg">${list.map((x) => `<button type="button" data-module="${esc(x.id)}" class="${x === m ? "on" : ""}">${esc(x.title)}</button>`).join("")}</div>` : ""}
    ${card(esc(m.title), `<p>${esc(m.about) || "Sem descrição."}</p>${m.context.length ? `<div class="scroll"><table><tbody>${m.context.map(([k, v]) => `<tr><td class="muted">${esc(k)}</td><td>${esc(v)}</td></tr>`).join("")}</tbody></table></div>` : ""}`, `plugin ${esc(m.plugin)}`)}
    ${m.exact ? "" : `<p class="muted small">Esta gravação só tem as amostras de CPU e o contexto do módulo. Para ver as etapas, grave com <code>/dream profiler start</code>.</p>`}
    <div class="grid g4">${m.count ? stat(esc(m.per[0]), fmt(m.count, 0), `${fmt(m.count / Math.max(1 / 60, r.meta.durationMs / 60000), 0)} por minuto`) : ""}${total ? stat("Tempo medido", m.count ? `${ms(total / m.count)}` : ms(total), m.count ? `por ${esc(m.unit)}; ${ms(total)} no total` : "somando todas as threads") : ""}${heavy ? stat("Etapa que mais pesa", esc(heavy.name), `${pct(heavy.own / Math.max(1e-9, total))} do tempo, ${each(heavy.own)}`) : ""}${samples ? stat("CPU do servidor", pct(samples / Math.max(1, cpu.total)), "parte das amostras de todas as threads") : ""}</div>
    ${m.gauges.length ? card("Valores", `<div id="o-gauges"></div>`, "lidos uma vez por segundo") : ""}
    ${m.stages.length ? card("Onde o tempo vai", `<div id="o-stages"></div>`, `clique para abrir${m.count ? `; tempo por ${esc(m.unit)}` : ""}`) + card("Todas as etapas", `${patterns}<div id="o-table"></div>`, "próprio = sem as etapas que rodam dentro") : ""}
    ${m.groups.map((g, i) => card(`Por ${esc(g.kind)}`, `${helpText(m.help(g.kind))}<div id="o-group-${i}"></div>`)).join("")}
    ${cpu.parts.length ? card("CPU por parte do código", `<div id="o-cpu"></div>`, `${fmt(samples, 0)} amostras, valores aproximados`) : ""}
    ${m.counters.length ? card("Contadores", `<div id="o-counters"></div>`) : ""}
    <p class="muted small">As medidas, os textos e os limites desta página vêm do próprio plugin. Os tempos incluem as esperas dentro de cada etapa e somam todas as threads.</p>`;
  el.querySelectorAll("[data-module]").forEach((b) => b.addEventListener("click", () => { location.hash = `#/r/${r.id}/modules/${encodeURIComponent(b.dataset.module)}`; }));
  if (m.gauges.length) table($("o-gauges"), [{ label: "Valor", value: (g) => g.name, html: (g) => `<b>${esc(g.name)}</b>${helpText(m.help(g.name))}` }, ...[["Média", "avg"], ["Menor", "min"], ["Maior", "max"], ["Último", "last"]].map(([label, k]) => ({ label, num: 1, value: (g) => g[k], html: (g) => `${fmt(g[k], 2)} ${esc(g.unit)}` }))], m.gauges);
  if (m.stages.length) {
    const item = (s, i) => ({ label: s.name, sub: `${fmt(s.calls, 0)}×, ${ns((s.total / Math.max(1, s.calls)) * 1e6)} cada`, title: m.help(s.name)?.meaning, value: s.total, color: i == null ? undefined : color(i), kids: s.kids.length ? [...s.kids.map((k) => item(k)), { label: "(o resto desta etapa)", value: s.own }] : undefined });
    openBars($("o-stages"), m.stages.map(item), { format: each, open: 1 });
    table($("o-table"), [{ label: "Etapa", value: (s) => s.name, html: (s) => `<b>${esc(s.name)}</b>${m.help(s.name)?.pattern ? "" : helpText(m.help(s.name))}` }, { label: "Parte", num: 1, value: (s) => s.own, html: (s) => pct(s.own / Math.max(1e-9, total)) }, { label: "Próprio", num: 1, value: (s) => s.own, html: (s) => each(s.own) }, { label: "Total", num: 1, value: (s) => s.total, html: (s) => each(s.total) }, { label: "Vezes", num: 1, value: (s) => s.calls, html: (s) => fmt(s.calls, 0) }, { label: "Cada vez", num: 1, value: (s) => s.total / s.calls, html: (s) => { const limit = find(m.limits, s.name)?.[1]; return `<span class="${limit ? level(s.total / s.calls, limit, limit * 3) : ""}">${ns((s.total / s.calls) * 1e6)}</span>`; } }, { label: "Pior", num: 1, value: (s) => s.max, html: (s) => ms(s.max) }], names, { sort: 2, filter: o.filter, search: "Filtrar etapa…" });
  }
  m.groups.forEach((g, i) => { const all = sum(g.rows.map((x) => x.total)); table($(`o-group-${i}`), [{ label: "Nome", value: (x) => x.name }, { label: "Parte", num: 1, value: (x) => x.total, html: (x) => pct(x.total / Math.max(1e-9, all)) }, { label: "Vezes", num: 1, value: (x) => x.calls, html: (x) => fmt(x.calls, 0) }, { label: "Cada vez", num: 1, value: (x) => x.total / Math.max(1, x.calls), html: (x) => ms(x.total / Math.max(1, x.calls)) }, { label: "Pior", num: 1, value: (x) => x.max, html: (x) => ms(x.max) }], g.rows, { sort: 1 }); });
  if (cpu.parts.length) openBars($("o-cpu"), cpu.parts.map((p, i) => ({ label: p.label, title: m.help(p.label)?.meaning, value: p.samples, color: color(i), kids: [...p.methods].map(([f, v]) => ({ label: splitFrame(f)[1], title: f, value: v })) })), { format: (v) => pct(v / Math.max(1, cpu.total), 2), open: 1 });
  if (m.counters.length) table($("o-counters"), [{ label: "Contador", value: (c) => c[0], html: (c) => `<b>${esc(c[0])}</b>${helpText(m.help(c[0]))}` }, { label: "Total", num: 1, value: (c) => c[1], html: (c) => fmt(c[1], 0) }, ...(m.count ? [{ label: `Por ${esc(m.unit)}`, num: 1, value: (c) => c[1] / m.count, html: (c) => fmt(c[1] / m.count, 2) }] : [])], m.counters);
}

/** Sections for the text for an AI: [{ title, lines }]. full: whole lists. */
export function moduleSections(r, tableOf, full) {
  const top = (list, n) => (full ? list : list.slice(0, n));
  return modulesOf(r).map((m) => {
    const total = sum(m.stages.map((s) => s.total)), each = (v) => ms(m.count ? v / m.count : v), names = byName(m), lines = [], used = new Set();
    const note = (name) => { const e = find(m.explain, name); if (e) used.add(e); };
    const block = (title, head, rows) => { if (rows.length) lines.push("", `**${title}**`, "", ...tableOf(head, rows)); };
    lines.push(`Medido pelo próprio plugin ${m.plugin}, em todas as threads: não some com o tempo do tick. ${m.about}`.trim());
    if (m.failed) lines.push("", "O módulo deu erro durante a gravação: os números podem estar incompletos.");
    if (!m.exact) lines.push("", "Esta gravação não mediu as etapas, só contexto, valores e amostras de CPU.");
    if (m.count) lines.push("", `${m.per[0]}: ${fmt(m.count, 0)}. Tempo medido por ${m.unit}: ${ms(total / m.count)}.`);
    block("Contexto", ["Dado", "Valor"], m.context);
    top(names, 25).forEach((s) => note(s.name));
    block(`Etapas (${full ? `todas as ${names.length}` : `as 25 de maior tempo próprio, de ${names.length}`}; próprio = sem as etapas de dentro)`, ["Etapa", "Parte", `Próprio${m.count ? ` por ${m.unit}` : ""}`, `Total${m.count ? ` por ${m.unit}` : ""}`, "Vezes", "Cada vez", "Pior"], top(names, 25).map((s) => [s.name, pct(s.own / Math.max(1e-9, total)), each(s.own), each(s.total), fmt(s.calls, 0), ns((s.total / s.calls) * 1e6), ms(s.max)]));
    for (const g of m.groups) { const all = sum(g.rows.map((x) => x.total)); note(g.kind); block(`Por ${g.kind}`, ["Nome", "Parte", "Vezes", "Cada vez", "Pior"], top(g.rows, 20).map((x) => [x.name, pct(x.total / Math.max(1e-9, all)), fmt(x.calls, 0), ms(x.total / Math.max(1, x.calls)), ms(x.max)])); }
    m.gauges.forEach((g) => note(g.name));
    block("Valores lidos a cada segundo", ["Valor", "Média", "Menor", "Maior"], m.gauges.map((g) => [g.name, ...[g.avg, g.min, g.max].map((v) => `${fmt(v, 2)} ${g.unit}`)]));
    m.counters.forEach(([n]) => note(n));
    block("Contadores", ["Contador", "Total"], top(m.counters, 30).map(([n, v]) => [n, fmt(v, 0)]));
    m.cpuParts.parts.forEach((p) => note(p.label));
    block("CPU por parte do código (amostras de todas as threads, aproximado)", ["Parte", "CPU do servidor", "Métodos que mais pesam"], m.cpuParts.parts.map((p) => [p.label, pct(p.samples / Math.max(1, m.cpuParts.total), 2), top([...p.methods].sort((a, b) => b[1] - a[1]), 5).map(([f, v]) => `\`${splitFrame(f)[1]}\` ${pct(v / p.samples, 0)}`).join(", ")]));
    block("O que significa", ["Nome", "O que é", "Normal", "Como reduzir"], [...used].map((e) => [e[0], e[1], e[2] || "–", e[3] || "–"]));
    return { title: `Módulo: ${m.title}`, lines };
  });
}
