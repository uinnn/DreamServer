// One report: a menu on the side, one subject per tab. Tabs are drawn only when opened.
import { esc, fmt, pct, avg, sum, peak, known, bytes, dur, ms, ns, css, level, idDate, short, simple, splitFrame, column, tpCommand, card, stat, bar, pill, empty, copyButton, table, segments } from "./util.js";
import { line, donut, bars, columns, scatter, color, resetGroups, COLORS } from "./charts.js";
import { timeByOwner, childrenOf, dominantPath, LIBRARIES, ownerResolver, ownerOfName, pluginsOf, onlyPlugin } from "./stacks.js";
import { openBars } from "./bars.js";
import { bySubject } from "./explain.js";
import { explainMethod, explainSubject, closeExplain } from "./explain-panel.js";
import { diagnose, health } from "./diagnose.js";
import { renderMap } from "./map.js";
import { tuning, suggestions, bindSuggestions } from "./tuning.js";

const $ = (id) => document.getElementById(id);

// ---------------------------------------------------------------- numbers used by several tabs
function facts(r) {
  if (r.facts) return r.facts;
  const t = r.timings?.sampledTicks ? r.timings : null, mspt = Math.max(0.001, r.ticks.avg / 1000), n = Math.max(1, t?.sampledTicks || 1);
  const f = { t, mspt, per: (nanos) => nanos / 1e6 / n, server: r.threads.find((x) => x.name === "Server thread"), findings: diagnose(r) };
  f.health = health(f.findings);
  if (t) {
    const add = (list, i, v) => sum(list.map((x) => x[i])) * v;
    f.entities = f.per(sum(t.worlds.map((w) => add(w.entityTypes, 1, 1))));
    f.blocks = f.per(sum(t.worlds.map((w) => add(w.blockTypes, 1, 1))));
    f.plugins = new Map();
    const plugin = (name) => { if (!f.plugins.has(name)) f.plugins.set(name, { name, events: 0, tasks: 0, async: 0 }); return f.plugins.get(name); };
    for (const l of t.listeners) plugin(l[0]).events += f.per(l[4]);
    for (const k of t.tasks) plugin(k[0]).tasks += f.per(k[2]);
    for (const k of t.asyncTasks || []) plugin(k[0]).async += k[5] / 1e6;
    for (const l of t.asyncListeners || []) plugin(l[0]).async += l[4] / 1e6;
    f.tasks = sum([...f.plugins.values()].map((p) => p.tasks));
    const st = t.stages, stage = (name) => { let v = 0; st.name.forEach((x, i) => { if (x === name && st.nanos[i] > v) v = st.nanos[i]; }); return v / 1e6 / Math.max(1, st.ticks); };
    f.chunkStage = stage("chunkSource"); f.connection = stage("connection"); f.scheduled = stage("tickPending");
  }
  return (r.facts = f);
}
/** Where a tick goes, from the exact timings. Events run inside the other parts, so they are not a slice. */
function tickParts(r) {
  const f = facts(r), link = (tab) => `#/r/${r.id}/${tab}`;
  const parts = [{ label: "Entidades", value: f.entities, href: link("entities"), color: css("--c2") }, { label: "Blocos com função", value: f.blocks, href: link("blocks"), color: css("--c5") },
    { label: "Chunks", value: f.chunkStage, href: link("chunks"), color: css("--c4") }, { label: "Rede e comandos", value: f.connection, href: link("network"), color: css("--c1") },
    { label: "Tarefas de plugins", value: f.tasks, href: link("plugins"), color: css("--c6") }, { label: "Água, areia e redstone agendadas", value: f.scheduled, href: link("tick"), color: css("--c3") }];
  const rest = f.mspt - sum(parts.map((p) => p.value));
  if (rest > 0.02 * f.mspt) parts.push({ label: "Resto do tick", value: rest, href: link("tick"), color: css("--muted") });
  return parts;
}
const noTimings = (r) => empty(r.meta.trigger ? "A caixa-preta só mede isto quando o lag continua depois do pico. Para ver sempre, grave com <code>/dream profiler start</code>." : "Este relatório não tem medição exata (<code>profiler.instrument</code> desligado).");

// ---------------------------------------------------------------- findings
const done = (title) => "dp-done:" + title.replace(/[\d.,]+/g, "#");
function findingHtml(r, f) {
  const solved = localStorage.getItem(done(f.title));
  return `<div class="finding ${f.level}${solved ? " solved" : ""}"><span class="dot" aria-hidden="true">${{ bad: "!", warn: "!", info: "i", good: "✓" }[f.level]}</span><div>
    <div class="ftitle">${esc(f.title)}</div><div class="muted">${esc(f.evidence)}</div>${f.fix ? `<div class="fix">${f.fix}</div>` : ""}${suggestions(f.apply)}
    <div class="factions">${f.link ? `<a class="btn tiny" href="#/r/${r.id}/${f.link}">Ver detalhes</a>` : ""}${f.level === "good" ? "" : `<button class="btn tiny" type="button" data-done="${esc(done(f.title))}">${solved ? "Reabrir" : "Marcar como visto"}</button>`}</div></div></div>`;
  // f.fix comes from fixed strings in diagnose.js, so it may carry <code>
}
function bindFindings(el, redraw) {
  bindSuggestions(el);
  el.querySelectorAll("[data-done]").forEach((b) => b.addEventListener("click", () => { const k = b.dataset.done; if (localStorage.getItem(k)) localStorage.removeItem(k); else localStorage.setItem(k, "1"); redraw(); }));
}
function triggerHtml(r) {
  const tr = r.meta.trigger;
  if (!tr) return "";
  const spike = r.ticks.spikes.reduce((best, s) => (Math.abs(s[1] - tr.offsetMs) <= 5 && (!best || s[2] > best[2]) ? s : best), null);
  const title = tr.kind === "spike" ? `um tick levou ${fmt(tr.value, 0)} ms` : tr.kind === "freeze" ? `o servidor estava congelado havia ${fmt(tr.value / 1000, 0)} s` : `o TPS ficou em ${fmt(tr.value, 1)}`;
  const limit = tr.kind === "low-tps" ? `abaixo de ${fmt(tr.limit, 1)} TPS` : `${fmt(tr.limit, 0)} ms`;
  return `<div class="finding warn"><span class="dot" aria-hidden="true">!</span><div><div class="ftitle">A caixa-preta gravou este lag: ${title}</div>
    <div class="muted">Aconteceu ${dur(tr.offsetMs)} depois do começo do relatório (limite: ${limit}). ${r.timings ? "O lag continuou, então o custo exato de entidades, chunks e plugins foi medido a partir dali." : (tr.kind === "freeze" ? "O relatório foi gravado com o servidor ainda preso" : "O lag não continuou") + ", então não há custo exato por entidade, chunk ou plugin."}</div>
    ${spike ? `<div class="factions"><a class="btn tiny" href="#/r/${r.id}/spikes/${spike[0]}">Ver esse tick</a></div>` : ""}</div></div>`;
}

// ---------------------------------------------------------------- tabs
const TABS = {
  overview: ["Visão geral", (el, r) => {
    const f = facts(r), t = r.ticks, tps = avg(column(r, "tps")), heap = peak(column(r, "heapUsed")), gc = sum(r.gc.map((g) => g.pauseMs));
    const open = f.findings.filter((x) => x.level !== "good" && x.level !== "info" && !localStorage.getItem(done(x.title)));
    const tone = f.health >= 80 ? "good" : f.health >= 50 ? "warn" : "bad";
    el.innerHTML = `${triggerHtml(r)}
      <div class="hero"><div class="card score ${tone}"><svg viewBox="0 0 120 120" aria-hidden="true"><circle cx="60" cy="60" r="50"/><circle class="v" cx="60" cy="60" r="50" stroke-dasharray="${(f.health / 100) * 314.2} 314.2" transform="rotate(-90 60 60)"/></svg><b>${f.health}</b><span>${f.health >= 80 ? "Saudável" : f.health >= 50 ? "Precisa de atenção" : "Com problemas"}</span><small class="muted" title="100, menos 18 por problema grave e 7 por aviso">saúde de 0 a 100</small></div>
        <div class="grid g4">${stat("TPS médio", fmt(tps, 2), "ideal: 20", level(20 - tps, 0.3, 2))}
          ${stat("Tempo por tick (MSPT)", fmt(f.mspt, 1) + " ms", `${pct(f.mspt / 50, 0)} do limite de 50 ms`, level(f.mspt, 30, 50))}
          ${stat("99% dos ticks abaixo de", fmt(t.percentiles.p99 / 1000, 1) + " ms", `pior: ${fmt(t.percentiles.max / 1000, 0)} ms`, level(t.percentiles.p99 / 1000, 40, 50))}
          ${stat("Picos de lag", fmt(t.spikes.length, 0), "ticks acima de 50 ms", level(t.spikes.length / Math.max(1, t.count), 0.001, 0.01))}
          ${stat("Memória no pico", bytes(heap), `${pct(heap / r.system.maxHeap, 0)} de ${bytes(r.system.maxHeap)}`, level(heap / r.system.maxHeap, 0.8, 0.92))}
          ${stat("Pausas do GC", fmt(gc, 0) + " ms", `${r.gc.length} coletas`, level(gc / Math.max(1, r.meta.durationMs), 0.01, 0.05))}
          ${stat("Jogadores", fmt(peak(column(r, "players")), 0), "no pico")}${stat("Entidades", fmt(avg(column(r, "entities")), 0), `${fmt(avg(column(r, "chunks")), 0)} chunks carregados`)}</div></div>
      <div class="grid g2"><div class="card"><h2>O que fazer primeiro<small><a href="#/r/${r.id}/diagnosis">ver tudo (${f.findings.length})</a></small></h2><div class="findings" id="o-top">${open.slice(0, 3).map((x) => findingHtml(r, x)).join("") || empty("Nenhum problema em aberto.")}</div></div>
        <div class="stack">${card("Para onde vai cada tick", `<div id="o-donut"></div>`, f.t ? "clique numa parte para abrir" : "")}${card("Tempo por tick", `<div id="o-mspt"></div>`, "linha tracejada: limite de 50 ms")}</div></div>`;
    bindFindings($("o-top"), () => TABS.overview[1](el, r));
    if (f.t) donut($("o-donut"), tickParts(r), { format: ms, center: fmt(f.mspt, 1), note: "ms por tick", max: 8 });
    else if (f.server) donut($("o-donut"), timeByOwner(r, f.server).map((o) => ({ label: o.name, value: o.samples })), { format: (v) => fmt(v, 0) + " amostras", center: "CPU", note: "por componente" });
    line($("o-mspt"), column(r, "t"), [{ name: "pior do segundo", values: column(r, "msptMax"), color: css("--c2") }, { name: "média", values: column(r, "msptAvg"), color: css("--local-ink") }], { unit: " ms", threshold: 50, height: 170, marks: spikeMarks(r) });
  }],

  diagnosis: ["Diagnóstico", (el, r) => {
    const f = facts(r), count = (l) => f.findings.filter((x) => x.level === l).length;
    el.innerHTML = `${triggerHtml(r)}<div class="tools"><div id="d-filter"></div><button class="btn" id="d-copy" type="button">Copiar resumo</button></div><div class="findings" id="d-list"></div>
      <p class="muted small">Os botões de aplicar mudam o dream.yml na hora e podem ser desfeitos em <a href="#/tuning">Ajustes</a>. Depois de mudar, grave de novo e use Comparar para ver o efeito.</p>`;
    let show = "all";
    const draw = () => {
      const list = f.findings.filter((x) => show === "all" || x.level === show).sort((a, b) => !!localStorage.getItem(done(a.title)) - !!localStorage.getItem(done(b.title)));
      $("d-list").innerHTML = list.map((x) => findingHtml(r, x)).join("") || empty("Nada aqui.");
      bindFindings($("d-list"), draw);
    };
    segments($("d-filter"), [["all", `Todos ${f.findings.length}`], ["bad", `Graves ${count("bad")}`], ["warn", `Avisos ${count("warn")}`], ["info", `Informações ${count("info")}`]], show, (v) => { show = v; draw(); });
    $("d-copy").dataset.copy = summaryText(r);
    draw();
  }],

  timeline: ["Linha do tempo", (el, r) => {
    const x = column(r, "t"), g = { group: "timeline", height: 170 }, gcMarks = r.gc.map((v) => ({ x: v.t / 1000, label: `GC: ${fmt(v.pauseMs, 1)} ms (${v.cause})` }));
    const charts = [["Tempo por tick", "linhas: os 20 piores picos, clique para abrir", [["pior do segundo", "msptMax", "--c2"], ["média", "msptAvg", "--local-ink"]], { unit: " ms", threshold: 50, marks: spikeMarks(r) }],
      ["TPS", "", [["TPS", "tps", "--remote"]], { min: 0, max: 21, threshold: 20, low: true }],
      ["Memória", "linhas: coletas do GC", [["reservada", "heapCommitted", "--muted"], ["em uso", "heapUsed", "--c1"]], { format: bytes, marks: gcMarks }],
      ["Pausas do GC", "", [["pausa", "gcPauseMs", "--danger"]], { unit: " ms", area: true }],
      ["Jogadores", "", [["jogadores", "players", "--c4"]], { area: true }], ["Entidades", "", [["entidades", "entities", "--c2"]], { area: true }], ["Chunks carregados", "", [["chunks", "chunks", "--c3"]], { area: true }]];
    el.innerHTML = `<p class="muted">Passe o mouse em qualquer gráfico: o cursor anda junto em todos, para ligar causa e efeito.</p><div class="grid g2">${charts.map(([title, hint], i) => card(title, `<div id="t-${i}"></div>`, hint)).join("")}${card("CPU", `<div id="t-cpu"></div>`)}</div>`;
    charts.forEach(([, , series, opt], i) => line($("t-" + i), x, series.map(([name, key, c]) => ({ name, values: column(r, key), color: css(c) })), { ...g, ...opt }));
    const machine = column(r, "cpuMachine"), own = column(r, "cpuProcess"), scale = (a) => a.map((v) => Math.max(0, v) * 100);
    line($("t-cpu"), x, [...(known(machine) ? [{ name: "máquina", values: scale(machine), color: css("--muted") }] : []), { name: "servidor", values: scale(own), color: css("--c3") }], { ...g, unit: "%", min: 0, legend: true });
  }],

  tick: ["Tick por dentro", (el, r) => {
    const f = facts(r), edges = [5, 10, 20, 30, 40, 50, 75, 100, 200, 500, Infinity], counts = edges.map(() => 0);
    for (const us of r.ticks.micros) counts[edges.findIndex((e) => us / 1000 < e)]++;
    el.innerHTML = `<div class="grid g2">${card("Para onde vai cada tick", `<div id="k-donut"></div>`)}${card("Quantos ticks em cada faixa", `<div id="k-hist"></div>`, "milissegundos; vermelho = lag")}</div>
      ${card("Etapas do tick", `<div id="k-tree"></div>`, "medidas do próprio jogo, tempo médio por tick")}`;
    if (f.t) donut($("k-donut"), tickParts(r), { format: ms, center: fmt(f.mspt, 1), note: "ms por tick", max: 8 }); else $("k-donut").innerHTML = noTimings(r);
    columns($("k-hist"), counts.map((n, i) => ({ label: i ? (edges[i] === Infinity ? "500+" : `${edges[i - 1]}–${edges[i]}`) : "< 5", value: n, color: edges[i] > 50 ? css("--danger") : css("--local-ink"), tip: pct(n / Math.max(1, r.ticks.count)) + " dos ticks" })));
    if (!f.t) { $("k-tree").innerHTML = noTimings(r); return; }
    const st = f.t.stages, kids = st.name.map(() => []);
    for (let i = 1; i < st.name.length; i++) kids[st.parent[i]].push(i);
    const cost = (i) => st.nanos[i] / 1e6 / Math.max(1, st.ticks);
    const row = (i, depth) => {
      const list = kids[i].filter((k) => cost(k) >= 0.005 && st.name[k] !== "nextTickWait").sort((a, b) => st.nanos[b] - st.nanos[a]);
      const head = `<span class="sname">${esc(stageName(st.name[i]))}</span>${bar(cost(i) / f.mspt)}<b>${ms(cost(i))}</b><em>${fmt(st.calls[i] / Math.max(1, st.ticks), 0)}×</em>`;
      return list.length ? `<details ${cost(i) / f.mspt > 0.15 || depth < 2 ? "open" : ""}><summary class="stage">${head}</summary><div class="inner">${list.map((k) => row(k, depth + 1)).join("")}</div></details>` : `<div class="stage leaf">${head}</div>`;
    };
    $("k-tree").innerHTML = kids[0].filter((k) => st.name[k] !== "nextTickWait" && cost(k) >= 0.005).map((k) => row(k, 0)).join("") || empty("Nada medido.");
  }],

  map: ["Mapa", renderMap],
  entities: ["Entidades", (el, r, o) => objects(el, r, o, true)],
  blocks: ["Blocos com função", (el, r, o) => objects(el, r, o, false)],

  ai: ["IA dos mobs", (el, r, o) => {
    const f = facts(r), t = f.t;
    if (!t?.ai?.length || !t.aiTicks) { el.innerHTML = t ? empty("Nenhum mob pensou durante a gravação, ou o relatório é de uma versão antiga.") : noTimings(r); return; }
    const per = (n) => n / 1e6 / t.aiTicks, kinds = { goal: ["Objetivos", "--c4"], behavior: ["Comportamentos", "--c1"], sensor: ["Sentidos", "--c3"] };
    const own = t.ai.filter((a) => a[1] !== "path"), paths = t.ai.filter((a) => a[1] === "path"), mobs = new Map();
    for (const a of own) { if (!mobs.has(a[0])) mobs.set(a[0], { label: short(a[0]), parts: {} }); const p = mobs.get(a[0]).parts; p[a[1]] = (p[a[1]] || 0) + per(a[3] + a[5]); }
    const total = sum(own.map((a) => per(a[3] + a[5]))), check = sum(own.map((a) => per(a[3]))), path = sum(paths.map((a) => per(a[5]))), found = sum(paths.map((a) => a[6])) / t.aiTicks;
    const name = (a) => TASKS[simple(a[2])] || simple(a[2]).replace(/(Goal|Sensor|Behavior)$/, "").replace(/([a-z])([A-Z])/g, "$1 $2");
    el.innerHTML = `<div class="grid g4">${stat("IA dos mobs", ms(total), `${pct(total / f.mspt)} do tick`, level(total / f.mspt, 0.2, 0.4))}${stat("Só decidindo", pct(check / Math.max(1e-9, total), 0), "verificando se há algo a fazer")}${stat("Calculando caminhos", ms(path), `${fmt(found, 1)} caminhos por tick, dentro das tarefas abaixo`, level(path / f.mspt, 0.05, 0.15))}${stat("Tipos de mob", fmt(mobs.size, 0), "com IA ativa")}</div>
      <div class="grid g2">${card("Quem mais pensa", `<div id="i-mobs"></div>`, "por tipo de mob")}${card("Em que eles pensam", `<div id="i-tasks"></div>`, "todas as espécies juntas")}</div>${card("Todas as tarefas", `<div id="i-table"></div>`, "decidir = verificar se deve começar ou continuar")}`;
    bars($("i-mobs"), [...mobs.values()].map((m) => ({ label: m.label, parts: Object.entries(kinds).map(([k, [n, c]]) => ({ name: n, value: m.parts[k] || 0, color: css(c) })) })), { format: ms, legend: Object.values(kinds).map(([n, c]) => ({ name: n, color: css(c) })) });
    const tasks = new Map();
    for (const a of own) { const k = name(a), v = tasks.get(k) || { label: k, parts: [{ name: "decidir", value: 0, color: css("--c2") }, { name: "agir", value: 0, color: css("--c4") }] }; v.parts[0].value += per(a[3]); v.parts[1].value += per(a[5]); tasks.set(k, v); }
    bars($("i-tasks"), [...tasks.values()], { format: ms, legend: [{ name: "decidir", color: css("--c2") }, { name: "agir", color: css("--c4") }] });
    table($("i-table"), [{ label: "Mob", value: (a) => short(a[0]) }, { label: "Tarefa", value: (a) => `${name(a)} ${simple(a[2])}`, html: (a) => `${esc(name(a))} <small class="mono muted">${esc(simple(a[2]))}</small>` }, { label: "Tipo", value: (a) => (kinds[a[1]] || ["Caminho"])[0] },
      { label: "Por tick", num: 1, value: (a) => a[3] + a[5], html: (a) => ms(per(a[3] + a[5])) }, { label: "Decidir", num: 1, value: (a) => a[3], html: (a) => ms(per(a[3])) }, { label: "Agir", num: 1, value: (a) => a[5], html: (a) => ms(per(a[5])) }, { label: "Vezes/tick", num: 1, value: (a) => (a[4] + a[6]) / t.aiTicks }, { label: "Pior", num: 1, value: (a) => a[7], html: (a) => ns(a[7]) }], t.ai, { sort: 3, filter: o.filter, search: "Filtrar por mob ou tarefa…" });
  }],

  plugins: ["Plugins", (el, r, o) => {
    const f = facts(r), t = f.t;
    if (!t) { el.innerHTML = noTimings(r); return; }
    const list = [...f.plugins.values()], main = sum(list.map((p) => p.events + p.tasks)), minutes = r.meta.durationMs / 60000;
    const top = [...list].sort((a, b) => b.events + b.tasks - a.events - a.tasks)[0];
    el.innerHTML = `<div class="grid g4">${stat("Plugins no tick", ms(main), `${pct(main / f.mspt)} do tick`, level(main / f.mspt, 0.1, 0.25))}${stat("O mais pesado", top ? esc(top.name) : "–", top ? ms(top.events + top.tasks) + " por tick" : "")}${stat("Trabalho assíncrono", fmt(sum(list.map((p) => p.async)) / 1000 / minutes, 2) + " s/min", "fora da thread principal")}${stat("Instalados", fmt(r.plugins.length, 0), `${list.length} com código medido`)}</div>
      <div class="grid g2">${card("No tick", `<div id="p-main"></div>`, "causa lag direto")}${card("Assíncrono", `<div id="p-async"></div>`, "não trava o tick, mas usa CPU")}</div>
      ${card("Eventos", `<div id="p-events"></div>`, "ouvintes que rodam na thread principal")}<div class="grid g2">${card("Tarefas agendadas", `<div id="p-tasks"></div>`, "na thread principal")}${card("Eventos assíncronos", `<div id="p-aevents"></div>`)}</div>${card("Tarefas assíncronas", `<div id="p-atasks"></div>`, "CPU = calculando; o resto do tempo é espera")}`;
    bars($("p-main"), list.map((p) => ({ label: p.name, parts: [{ name: "eventos", value: p.events, color: css("--c1") }, { name: "tarefas", value: p.tasks, color: css("--c2") }] })), { format: ms, legend: [{ name: "eventos", color: css("--c1") }, { name: "tarefas", color: css("--c2") }] });
    bars($("p-async"), list.map((p) => ({ label: p.name, parts: [{ value: p.async / 1000 / minutes, color: css("--c3") }] })), { format: (v) => fmt(v, 2) + " s/min" });
    const n = t.sampledTicks, opt = { filter: o.filter, search: "Filtrar…" };
    const event = (async) => [{ label: "Plugin", value: (l) => l[0], html: (l) => `<b>${esc(l[0])}</b>` }, { label: "Evento", value: (l) => l[1], html: (l) => `${esc(l[1])} <small class="muted">${esc(l[3].toLowerCase())}</small>` }, { label: "Classe", value: (l) => simple(l[2]), cls: "mono name" },
      ...(async ? [{ label: "Total", num: 1, value: (l) => l[4], html: (l) => ns(l[4]) }, { label: "Vezes", num: 1, value: (l) => l[5] }] : [{ label: "Por tick", num: 1, value: (l) => l[4], html: (l) => ms(f.per(l[4])) }, { label: "Vezes/tick", num: 1, value: (l) => l[5] / n }]),
      { label: "Média", num: 1, value: (l) => l[4] / Math.max(1, l[5]), html: (l) => ns(l[4] / Math.max(1, l[5])) }, { label: "Pior", num: 1, value: (l) => l[6], html: (l) => ns(l[6]) }];
    table($("p-events"), event(false), t.listeners, { ...opt, sort: 3, empty: "Nenhum evento de plugin rodou nos ticks medidos." });
    table($("p-aevents"), event(true), t.asyncListeners || [], { ...opt, sort: 3, empty: "Nenhum evento assíncrono (chat, pré-login) nesta gravação." });
    const task = [{ label: "Plugin", value: (k) => k[0], html: (k) => `<b>${esc(k[0])}</b>` }, { label: "Classe", value: (k) => simple(k[1]), cls: "mono name" }];
    table($("p-tasks"), [...task, { label: "Por tick", num: 1, value: (k) => k[2], html: (k) => ms(f.per(k[2])) }, { label: "Média", num: 1, value: (k) => k[2] / Math.max(1, k[3]), html: (k) => ns(k[2] / Math.max(1, k[3])) }, { label: "Pior", num: 1, value: (k) => k[4], html: (k) => ns(k[4]) }], t.tasks, { ...opt, sort: 2, empty: "Nenhuma tarefa rodou nos ticks medidos." });
    table($("p-atasks"), [...task, { label: "CPU por minuto", num: 1, value: (k) => k[5], html: (k) => fmt(k[5] / 1e9 / minutes, 2) + " s" }, { label: "Esperando", num: 1, value: (k) => 1 - k[5] / Math.max(1, k[2]), html: (k) => pct(Math.max(0, 1 - k[5] / Math.max(1, k[2])), 0) }, { label: "Vezes/min", num: 1, value: (k) => k[3] / minutes }, { label: "Duração média", num: 1, value: (k) => k[2] / Math.max(1, k[3]), html: (k) => ns(k[2] / Math.max(1, k[3])) }, { label: "Pior", num: 1, value: (k) => k[4], html: (k) => ns(k[4]) }], t.asyncTasks || [], { ...opt, sort: 2, empty: "Nenhuma tarefa assíncrona nesta gravação." });
  }],

  chunks: ["Chunks", (el, r) => {
    const t = facts(r).t;
    if (!t) { el.innerHTML = noTimings(r); return; }
    const io = t.chunkIo, gen = t.generation || {}, created = sum(Object.values(t.newChunkCount || {})), minutes = r.meta.durationMs / 60000, av = (v) => v[0] / Math.max(1, v[1]);
    const groups = [["Carregar do disco", "read", [["read", "Ler do disco"], ["decode", "Descompactar e interpretar"], ["parse", "Montar o chunk"]], io, "--c4"], ["Salvar", "compress", [["snapshot", "Copiar (na thread principal)"], ["serialize", "Gerar os dados"], ["compress", "Comprimir"], ["write", "Gravar no disco"]], io, "--c2"],
      ["Gerar terreno novo", "terrain", Object.entries(GENERATION), gen, "--c3"]];
    el.innerHTML = `<div class="grid g4">${stat("Chunks gerados", fmt(created, 0), `${fmt(created / minutes, 0)} por minuto`, level(created / minutes, 200, 1500))}${stat("Lidos do disco", fmt(io.read?.[1] || 0, 0), io.read ? ns(av(io.read)) + " cada leitura" : "nenhum nesta gravação")}${stat("Gravações", fmt(io.write?.[1] || 0, 0), io.write ? ns(av(io.write)) + " cada" : "nenhuma nesta gravação")}${stat("Salvar, por tick", ms((io.snapshot?.[0] || 0) / 1e6 / Math.max(1, r.ticks.count)), "cópia feita na thread principal", level((io.snapshot?.[0] || 0) / 1e6 / Math.max(1, r.ticks.count), 1, 3))}</div>
      <div class="grid g3">${groups.map(([title], i) => card(title, `<div id="c-${i}"></div>`, "tempo médio por chunk")).join("")}</div>
      ${created ? card("Onde o terreno foi gerado", `<div id="c-worlds"></div><p class="small"><a href="#/r/${r.id}/map">Abrir o mapa</a> e escolher “Chunks novos”.</p>`) : ""}${card("Todas as etapas", `<div id="c-table"></div>`, "gerar e gravar rodam fora da thread principal; o tempo de gerar inclui a fila")}`;
    groups.forEach(([, , steps, from, c], i) => bars($("c-" + i), steps.filter(([k]) => from[k]?.[1]).map(([k, label]) => ({ label, sub: fmt(from[k][1], 0) + "×", parts: [{ value: av(from[k]), color: css(c) }], tip: `pior: ${ns(from[k][2])}` })), { format: ns, limit: 14 }));
    if (created) bars($("c-worlds"), Object.entries(t.newChunkCount).map(([label, v]) => ({ label, parts: [{ value: v, color: css("--c3") }] })), { format: (v) => fmt(v, 0) + " chunks" });
    const rows = groups.flatMap(([title, , steps, from]) => steps.filter(([k]) => from[k]?.[1]).map(([k, label]) => [title, label, ...from[k]]));
    table($("c-table"), [{ label: "Fase", value: (x) => x[0] }, { label: "Etapa", value: (x) => x[1] }, { label: "Vezes", num: 1, value: (x) => x[3], html: (x) => fmt(x[3], 0) }, { label: "Média", num: 1, value: (x) => x[2] / x[3], html: (x) => ns(x[2] / x[3]) }, { label: "Pior", num: 1, value: (x) => x[4], html: (x) => ns(x[4]) }, { label: "Total", num: 1, value: (x) => x[2], html: (x) => ns(x[2]) }], rows, { sort: 5, search: "", empty: "Nenhum chunk foi carregado, gerado ou salvo." });
  }],

  network: ["Rede", (el, r, o) => {
    const net = facts(r).t?.network;
    if (!net) { el.innerHTML = noTimings(r); return; }
    const players = net.players.filter((p) => p.name || p.in[0] + p.out[0]), named = players.filter((p) => p.name), x = net.seconds.map((s) => s[0]);
    const gaps = net.seconds.map((s, i) => Math.max(0.5, i ? s[0] - net.seconds[i - 1][0] : 1)), rate = (i) => net.seconds.map((s, k) => s[i] / gaps[k]), out = rate(2), inn = rate(1);
    const pings = named.filter((p) => p.ping >= 0);
    el.innerHTML = `<p class="muted">Tamanhos medidos antes da compressão; o que passa pelo cabo costuma ser bem menor.</p>
      <div class="grid g4">${stat("Enviado", bytes(avg(out)) + "/s", `pico: ${bytes(peak(out))}/s`)}${stat("Recebido", bytes(avg(inn)) + "/s", `pico: ${bytes(peak(inn))}/s`)}${stat("Pacotes enviados", fmt(avg(rate(4)), 0) + "/s", `recebidos: ${fmt(avg(rate(3)), 0)}/s`)}${stat("Ping médio", pings.length ? fmt(avg(pings.map((p) => p.ping)), 0) + " ms" : "–", `${named.length} jogadores`, pings.length ? level(avg(pings.map((p) => p.ping)), 120, 250) : "")}</div>
      <div class="grid g2">${card("Tráfego", `<div id="n-line"></div>`, "por segundo")}${card("Quem mais recebe", `<div id="n-who"></div>`, "total enviado a cada jogador")}</div>
      ${card("Jogadores", `<div id="n-players"></div>`, "clique num jogador para ver os pacotes dele")}<div class="grid g2">${card("Pacotes que o servidor envia", `<div id="n-out"></div>`, "por tipo")}${card("Pacotes que chegam", `<div id="n-in"></div>`, "por tipo")}</div>`;
    line($("n-line"), x, [{ name: "enviado", values: out, color: css("--c4") }, { name: "recebido", values: inn, color: css("--c3") }], { format: (v) => bytes(v) + "/s" });
    bars($("n-who"), named.map((p) => ({ label: p.name, parts: [{ value: p.out[1], color: css("--c4") }] })), { format: bytes });
    let shown = null;
    const types = () => {
      const from = shown ? shown.types : net.types;
      for (const dir of ["out", "in"]) bars($("n-" + dir), from.filter((v) => v[1] === dir).map((v) => ({ label: PACKETS[v[0]] || v[0], sub: PACKETS[v[0]] ? v[0] : "", parts: [{ value: v[3], color: css(dir === "out" ? "--c4" : "--c3") }], tip: `${fmt(v[2], 0)} pacotes, ${bytes(v[3] / Math.max(1, v[2]))} cada` })), { format: bytes });
      el.querySelectorAll("#n-out, #n-in").forEach((b) => { b.previousElementSibling.querySelector("small").textContent = shown ? `de ${shown.name || "conexões sem jogador"}` : "por tipo"; });
    };
    const s = (p) => Math.max(1, p.seconds);
    table($("n-players"), [{ label: "Jogador", value: (p) => p.name || "sem jogador (lista, login)", html: (p) => (p.name ? `<b>${esc(p.name)}</b>` : `<span class="muted">sem jogador (lista de servidores, login)</span>`) }, { label: "Enviado/s", num: 1, value: (p) => p.out[1] / s(p), html: (p) => bytes(p.out[1] / s(p)) }, { label: "Recebido/s", num: 1, value: (p) => p.in[1] / s(p), html: (p) => bytes(p.in[1] / s(p)) },
      { label: "Pacotes env./s", num: 1, value: (p) => p.out[0] / s(p), html: (p) => fmt(p.out[0] / s(p), 0) }, { label: "Pacotes rec./s", num: 1, value: (p) => p.in[0] / s(p), html: (p) => pill(fmt(p.in[0] / s(p), 0), level(p.in[0] / s(p), 80, 150) === "good" ? "" : level(p.in[0] / s(p), 80, 150)) },
      { label: "Ping", num: 1, value: (p) => p.ping, html: (p) => (p.ping < 0 ? "–" : pill(`${p.ping} ms`, level(p.ping, 120, 250))) }, { label: "Pior ping", num: 1, value: (p) => p.pingMax, html: (p) => (p.pingMax < 0 ? "–" : fmt(p.pingMax, 0) + " ms") }, { label: "Onde estava", value: (p) => `${p.world} ${p.x} ${p.z}`, html: (p) => (p.name ? `<span class="mono">${esc(p.world)} ${p.x}, ${p.z}</span>` : "") }], players, { sort: 1, filter: o.filter, search: "Filtrar jogador…", onRow: (p) => { shown = shown === p ? null : p; types(); } });
    types();
  }],

  cpu: ["CPU", (el, r, o) => {
    const f = facts(r), all = sum(r.threads.map((x) => x.samples));
    if (!r.threads.length) { el.innerHTML = empty("Sem amostras de CPU."); return; }
    el.innerHTML = `<div class="tools"><label class="field">Thread <select id="u-thread">${r.threads.map((th, i) => `<option value="${i}">${esc(th.name)} · ${fmt(th.samples, 0)} amostras</option>`).join("")}</select></label>
        <label class="field">Plugin <select id="u-plugin"></select></label><span class="muted small" id="u-note"></span></div>
      ${card("Para onde vai a CPU", `<div id="u-bars"></div>`, "clique para abrir; ? explica")}
      ${treeCard("u-tree", `<label><input type="checkbox" id="u-steps"> mostrar todos os passos</label>`)}
      ${card("Métodos mais pesados", `<div id="u-hot"></div>`, "onde a CPU realmente estava · clique para entender")}
      <div class="grid g2">${card("Quem usa a thread principal", `<div id="u-owners"></div>`, "por componente")}${card("Threads", `<div id="u-threads"></div>`, fmt(all, 0) + " amostras")}</div>`;
    const select = $("u-thread"), plugin = $("u-plugin"), owner = ownerResolver(r);
    let th = r.threads[0];
    const draw = () => {
      closeExplain();
      const whole = r.threads[+select.value], base = whole.total[0] || 1;
      th = plugin.value ? onlyPlugin(r, whole, plugin.value) : whole;
      $("u-note").textContent = plugin.value ? `Só o que passa por ${plugin.value}: ${pct(th.total[0] / base, 2)} da thread. As porcentagens são da thread inteira.` : "";
      subjectBars($("u-bars"), r, th, 1);
      renderTree($("u-tree"), r, th, $("u-steps").checked);
      const self = new Map();
      for (let i = 1; i < th.frame.length; i++) if (th.self[i]) self.set(th.frame[i], (self.get(th.frame[i]) || 0) + th.self[i]);
      const top = peak([...self.values()]);
      table($("u-hot"), [{ label: "Método", value: (x) => r.frames[x[0]], html: (x) => { const [p, n] = splitFrame(r.frames[x[0]]); return `<span class="muted">${esc(p)}</span>${esc(n)}`; }, cls: "mono name" }, { label: "De quem é", value: (x) => owner(x[0]).name, html: (x) => { const o = owner(x[0]); return o.plugin ? pill(o.name, "warn") : `<span class="muted">${esc(o.name)}</span>`; } },
        { label: "Parte da thread", num: 1, value: (x) => x[1], html: (x) => `<b>${pct(x[1] / base, x[1] / base < 0.01 ? 2 : 1)}</b>` }, { label: "", value: () => "", cls: "barcell", html: (x) => bar(x[1] / top) }], [...self], { sort: 2, limit: 25, search: "Filtrar método…", onRow: (x) => explainMethod(r, th, x[0]), empty: "Nenhuma amostra." });
    };
    const plugins = (want = "") => {
      const whole = r.threads[+select.value], list = pluginsOf(r, whole);
      plugin.innerHTML = `<option value="">${list.length ? "todos" : "nenhum apareceu nesta thread"}</option>${list.map(([name, v]) => `<option value="${esc(name)}">${esc(name)} · ${pct(v / (whole.total[0] || 1), 2)}</option>`).join("")}`;
      plugin.disabled = !list.length;
      plugin.value = list.some(([name]) => name === want) ? want : "";
    };
    select.addEventListener("change", () => { plugins(plugin.value); draw(); });
    plugin.addEventListener("change", draw);
    $("u-steps").addEventListener("change", () => renderTree($("u-tree"), r, th, $("u-steps").checked));
    plugins(o.filter); draw();
    if (f.server) donut($("u-owners"), timeByOwner(r, f.server).map((x) => ({ label: x.name + (x.plugin ? " (plugin)" : ""), value: x.samples })), { format: (v) => pct(v / f.server.samples), center: fmt(f.server.samples, 0), note: "amostras" });
    bars($("u-threads"), r.threads.map((th) => ({ label: th.name, parts: [{ value: th.samples, color: css("--c4") }] })), { format: (v) => pct(v / Math.max(1, all)), limit: 18 });
  }],

  spikes: ["Picos de lag", (el, r, o) => {
    if (o.item) { renderSpike(el, r, +o.item); return; }
    const t = r.ticks, traced = new Set((r.spikeTraces || []).map((s) => s.tick));
    el.innerHTML = `${card("Cada ponto é um tick acima de 50 ms", `<div id="s-dots"></div>`, "clique para abrir; a altura dobra rápido (escala logarítmica)")}
      <div class="grid g2">${card("Todos os picos", `<div id="s-table"></div>`, `${t.spikes.length} picos`)}${card("Coletas de lixo (GC)", `<div id="s-gc"></div>`, "uma pausa longa também vira pico")}</div>`;
    scatter($("s-dots"), t.spikes.slice(0, 1500).map(([i, at, us]) => ({ x: at / 1000, y: us / 1000, color: css(us > 200000 ? "--danger" : "--warn"), label: `<b>${fmt(us / 1000, 0)} ms</b><div class="muted">${dur(at)} após o início · tick #${i}</div>`, href: `#/r/${r.id}/spikes/${i}` })), { x1: r.meta.durationMs / 1000, threshold: 50, format: (v) => fmt(v, 0) + " ms" });
    if (!t.spikes.length) $("s-dots").innerHTML = empty("Nenhum tick passou de 50 ms.");
    table($("s-table"), [{ label: "Quando", value: (s) => s[1], html: (s) => dur(s[1]) }, { label: "Duração", num: 1, value: (s) => s[2], html: (s) => pill(fmt(s[2] / 1000, 0) + " ms", level(s[2] / 1000, 50, 200)) }, { label: "", value: () => "", html: (s) => `<span class="muted">${traced.has(s[0]) ? "com amostras ›" : "abrir ›"}</span>` }], t.spikes, { sort: 1, search: "", onRow: (s) => { location.hash = `#/r/${r.id}/spikes/${s[0]}`; }, empty: "Nenhum pico." });
    table($("s-gc"), [{ label: "Quando", value: (g) => g.t, html: (g) => dur(g.t) }, { label: "Causa", value: (g) => g.cause }, { label: "Pausa", num: 1, value: (g) => g.pauseMs, html: (g) => fmt(g.pauseMs, 1) + " ms" }, { label: "Coletor", value: (g) => g.name }], r.gc, { sort: 2, search: "", empty: "Nenhuma coleta durante a gravação." });
  }],

  memory: ["Memória", (el, r) => {
    const heap = column(r, "heapUsed"), x = column(r, "t"), total = sum(r.allocations.byClass.map((c) => c[1])), gc = sum(r.gc.map((g) => g.pauseMs)), minutes = r.meta.durationMs / 60000;
    const floor = r.gc.length ? Math.min(...heap.filter((v) => v > 0)) : 0;
    el.innerHTML = `<div class="grid g4">${stat("Pico", bytes(peak(heap)), `de ${bytes(r.system.maxHeap)}`, level(peak(heap) / r.system.maxHeap, 0.8, 0.92))}${stat("Menor uso", r.gc.length ? bytes(floor) : "–", "logo depois de uma limpeza")}${stat("Tempo em pausas", pct(gc / Math.max(1, r.meta.durationMs), 2), `${r.gc.length} coletas, ${fmt(gc, 0)} ms`, level(gc / Math.max(1, r.meta.durationMs), 0.01, 0.05))}${stat("Maior pausa", fmt(peak(r.gc.map((g) => g.longestPauseMs)), 0) + " ms", "", level(peak(r.gc.map((g) => g.longestPauseMs)), 100, 200))}</div>
      ${card("Memória em uso", `<div id="y-heap"></div>`, "linhas: coletas do GC")}
      <div class="finding info"><span class="dot" aria-hidden="true">i</span><div><div class="ftitle">Procurando um vazamento?</div><div class="muted">Aqui está o que foi <b>criado</b>. Para saber o que <b>fica preso</b> e quem segura, rode <code>/dream profiler memory 5</code> ou use “Analisar memória” na página Ao vivo.</div></div></div>
      ${card("O que mais cria objetos", `<div id="y-class"></div>`, r.meta.trigger ? "a caixa-preta não mede isto" : `≈ ${bytes(total / minutes)} por minuto, por amostragem · clique para abrir`)}<div class="grid g2">${card("Quem cria", `<div id="y-thread"></div>`, "por thread")}${card("Esperas por travas (locks)", `<div id="y-locks"></div>`, `esperas acima de ${r.meta.trigger ? 20 : 5} ms`)}</div>`;
    line($("y-heap"), x, [{ name: "reservada", values: column(r, "heapCommitted"), color: css("--muted") }, { name: "em uso", values: heap, color: css("--c1") }], { format: bytes, marks: r.gc.map((g) => ({ x: g.t / 1000, label: `${g.name}: ${fmt(g.pauseMs, 1)} ms (${g.cause})` })) });
    openBars($("y-class"), allocationGroups(r.allocations.byClass), { format: (v) => bytes(v / minutes) + "/min", open: 1 });
    bars($("y-thread"), r.allocations.byThread.map(([c, b]) => ({ label: c, parts: [{ value: b / minutes, color: css("--c1") }] })), { format: (v) => bytes(v) + "/min" });
    table($("y-locks"), [{ label: "Trava", value: (l) => l[0], cls: "mono name" }, { label: "Esperas", num: 1, value: (l) => l[1], html: (l) => fmt(l[1], 0) }, { label: "Total", num: 1, value: (l) => l[2], html: (l) => fmt(l[2], 1) + " ms" }, { label: "Maior", num: 1, value: (l) => l[3], html: (l) => fmt(l[3], 1) + " ms" }], r.locks, { sort: 2, empty: "Nenhuma thread esperou tanto por outra." });
  }],

  server: ["Servidor", (el, r) => {
    const m = r.meta, s = r.system;
    el.innerHTML = `<div class="grid g2">${card("Sistema", `<table class="kv">${[["Servidor", m.server], ["Template", m.template], ["Java", `${s.java} · ${s.vm} (${s.vendor})`], ["Sistema", `${s.os} · ${s.cores} núcleos · ${bytes(s.memory)} de RAM`], ["Heap máximo", `${bytes(s.maxHeap)} · GC: ${(s.gc || []).join(", ")}`], ["Distâncias", `visão ${m.viewDistance} · simulação ${m.simulationDistance}`], ["Ligado há", dur(s.uptimeMs)], ["Gravação", `${m.startedBy} · ${new Date(m.start).toLocaleString("pt-BR")} · uma amostra a cada ${m.intervalMs} ms`], ["Opções da JVM", (s.flags || []).join(" ") || "–"]].map(([k, v]) => `<tr><td class="muted">${k}</td><td>${esc(v)}</td></tr>`).join("")}</table>`)}
      <div class="stack">${card("Mundos", `<div id="v-worlds"></div>`)}${card("Plugins", `<div id="v-plugins"></div>`, `${r.plugins.length} instalados`)}</div></div>`;
    table($("v-worlds"), [{ label: "Mundo", value: (w) => w.name }, { label: "Jogadores", num: 1, value: (w) => w.players }, { label: "Entidades", num: 1, value: (w) => w.entities }, { label: "Blocos com função", num: 1, value: (w) => w.tileEntities }, { label: "Chunks", num: 1, value: (w) => w.chunks }], r.worlds, { sort: 4, search: "" });
    table($("v-plugins"), [{ label: "Plugin", value: (p) => p.name }, { label: "Versão", value: (p) => p.version, cls: "mono" }, { label: "Estado", value: (p) => (p.enabled ? "ativo" : "desativado"), html: (p) => pill(p.enabled ? "ativo" : "desativado", p.enabled ? "good" : "bad") }], r.plugins, { sort: 0, empty: "Nenhum plugin." });
  }],
};
const GROUPS = [["", ["overview", "diagnosis", "timeline", "spikes"]], ["O que pesa", ["tick", "map", "entities", "blocks", "ai", "plugins"]], ["Sistema", ["chunks", "network", "cpu", "memory", "server"]]];
const OLD = { diagnostico: "diagnosis", tempo: "timeline", stages: "tick", chunkio: "chunks", spike: "spikes", gc: "memory" }; // links of the previous version

// ---------------------------------------------------------------- entities and block entities
function objects(el, r, o, entities) {
  const f = facts(r), t = f.t;
  if (!t) { el.innerHTML = noTimings(r); return; }
  const types = new Map(), list = [];
  for (const w of t.worlds) {
    for (const [type, nanos, calls, max] of entities ? w.entityTypes : w.blockTypes) { const v = types.get(type) || { type, nanos: 0, calls: 0, max: 0 }; v.nanos += nanos; v.calls += calls; v.max = Math.max(v.max, max); types.set(type, v); }
    for (const e of entities ? w.entities : w.blocks) list.push(entities ? { world: w.name, type: e[0], x: e[2], y: e[3], z: e[4], nanos: e[5], max: e[7] } : { world: w.name, type: e[0], x: e[1], y: e[2], z: e[3], nanos: e[4], max: e[6] });
  }
  const all = [...types.values()].sort((a, b) => b.nanos - a.nanos), total = entities ? f.entities : f.blocks, count = sum(all.map((v) => v.calls)) / t.sampledTicks, top = all[0];
  el.innerHTML = `<div class="grid g4">${stat(entities ? "Custo das entidades" : "Custo dos blocos", ms(total), `${pct(total / f.mspt)} do tick`, level(total / f.mspt, 0.4, 0.65))}${stat("Quantidade", fmt(count, 0), "rodando por tick, em média")}${stat("Tipo mais pesado", top ? esc(short(top.type)) : "–", top ? `${ms(f.per(top.nanos))} por tick` : "")}${stat("Mais caro por unidade", all.length ? esc(short([...all].filter((v) => v.calls > t.sampledTicks / 4).sort((a, b) => b.nanos / b.calls - a.nanos / a.calls)[0]?.type || top.type)) : "–", "custa mais cada um")}</div>
    ${card("Custo por tipo", `<div id="e-bars"></div>`, entities ? "clique num tipo para ver as mais pesadas e onde estão" : "clique num tipo para ver os mais pesados e onde estão")}<div class="grid g2">${card("Por tipo", `<div id="e-types"></div>`)}${card(entities ? "As entidades mais pesadas" : "Os blocos mais pesados", `<div id="e-worst"></div>`, `<a href="#/r/${r.id}/map">ver no mapa</a>`)}</div>`;
  openBars($("e-bars"), all.map((v, k) => {
    const mine = list.filter((x) => x.type === v.type), rest = v.nanos - sum(mine.map((x) => x.nanos)), n = v.calls / t.sampledTicks;
    const kids = mine.map((x) => ({ label: `${x.x} ${x.y} ${x.z}`, sub: t.worlds.length > 1 ? x.world : "", value: f.per(x.nanos), action: copyButton(tpCommand(x.world, x.x, x.y + (entities ? 0 : 1), x.z), "tp") }));
    if (mine.length && rest > 0) kids.push({ label: "as demais, somadas", value: f.per(rest), color: css("--muted") });
    return { label: short(v.type), sub: `${fmt(n, n < 10 ? 1 : 0)} por tick, ${ns(v.nanos / v.calls)} cada`, value: f.per(v.nanos), color: color(k), kids };
  }), { format: ms, total: f.mspt, open: 0 });
  table($("e-types"), [{ label: "Tipo", value: (v) => short(v.type), html: (v) => `<b>${esc(short(v.type))}</b>` }, { label: "Por tick", num: 1, value: (v) => v.nanos, html: (v) => ms(f.per(v.nanos)) }, { label: "Do tick", num: 1, value: (v) => v.nanos, html: (v) => pct(f.per(v.nanos) / f.mspt) }, { label: "Quantos", num: 1, value: (v) => v.calls, html: (v) => fmt(v.calls / t.sampledTicks, v.calls / t.sampledTicks < 10 ? 1 : 0) }, { label: "Cada um", num: 1, value: (v) => v.nanos / v.calls, html: (v) => ns(v.nanos / v.calls) }, { label: "Pior", num: 1, value: (v) => v.max, html: (v) => ns(v.max) }], all, { sort: 1, filter: o.filter, search: "Filtrar tipo…" });
  table($("e-worst"), [{ label: "Tipo", value: (v) => short(v.type) }, { label: "Onde", value: (v) => `${v.world} ${v.x} ${v.y} ${v.z}`, html: (v) => `<span class="mono">${v.x} ${v.y} ${v.z}</span>${t.worlds.length > 1 ? ` <small class="muted">${esc(v.world)}</small>` : ""}` }, { label: "Por tick", num: 1, value: (v) => v.nanos, html: (v) => ns(v.nanos / t.sampledTicks) }, { label: "Pior", num: 1, value: (v) => v.max, html: (v) => ns(v.max) }, { label: "", value: () => "", html: (v) => copyButton(tpCommand(v.world, v.x, v.y + (entities ? 0 : 1), v.z), "tp") }], list, { sort: 2, filter: o.filter, search: "Filtrar por tipo ou lugar…" });
}

// ---------------------------------------------------------------- one lag spike
// only the worst ones: a line for each of hundreds would hide the chart
const spikeMarks = (r) => [...r.ticks.spikes].sort((a, b) => b[2] - a[2]).slice(0, 20).map((s) => ({ x: s[1] / 1000, label: `pico de ${fmt(s[2] / 1000, 0)} ms`, color: css("--danger"), href: `#/r/${r.id}/spikes/${s[0]}` }));
function renderSpike(el, r, tick) {
  const index = r.ticks.spikes.findIndex((s) => s[0] === tick), spike = r.ticks.spikes[index];
  if (!spike) { el.innerHTML = `<div class="card error">Pico do tick #${esc(tick)} não encontrado.</div>`; return; }
  const [, offset, micros] = spike, at = offset / 1000, trace = (r.spikeTraces || []).find((s) => s.tick === tick), th = trace?.samples ? { ...trace, name: "pico" } : null;
  const col = (n) => r.seconds.columns.indexOf(n), rows = r.seconds.rows.filter((v) => v[0] >= at - 10 && v[0] <= at + 5), row = rows.reduce((a, b) => (!a || Math.abs(b[0] - at) < Math.abs(a[0] - at) ? b : a), null);
  const near = r.gc.filter((g) => Math.abs(g.t - offset) <= Math.max(2000, micros / 1000)), around = r.ticks.micros.slice(Math.max(0, tick - 40), tick + 20), link = (s) => `#/r/${r.id}/spikes/${s[0]}`;
  let cause = "";
  if (near.some((g) => g.longestPauseMs > micros / 2000)) cause = `<div class="finding bad"><span class="dot">!</span><div><div class="ftitle">Provável causa: pausa do GC</div><div class="muted">A limpeza de memória parou o servidor por ${fmt(peak(near.map((g) => g.longestPauseMs)), 0)} ms perto deste tick.</div></div></div>`;
  else if (th) {
    const top = timeByOwner(r, th)[0], owner = ownerResolver(r);
    const doing = dominantPath(r, th).filter((x) => x.name && !x.name.startsWith("0x") && !LIBRARIES.has(owner(r.frames.indexOf(x.name)).name)).pop();
    if (doing || top) cause = `<div class="finding warn"><span class="dot">!</span><div><div class="ftitle">${doing ? `A thread principal estava em ${esc(doing.name.split(".").slice(-2).join("."))}` : `Mais presente: ${esc(top.name)}`}</div>
      <div class="muted">${doing ? `${pct(doing.share)} das amostras passam por <span class="mono">${esc(doing.name)}</span>. ` : ""}${top ? `Componente com mais tempo: ${esc(top.name)} (${pct(top.samples / trace.samples)}).` : ""}</div></div></div>`;
  }
  const prev = r.ticks.spikes[index - 1], next = r.ticks.spikes[index + 1];
  el.innerHTML = `<div class="tools"><a class="btn" href="#/r/${r.id}/spikes">‹ Todos os picos</a><span class="grow"></span>${prev ? `<a class="btn" href="${link(prev)}">‹ anterior</a>` : ""}${next ? `<a class="btn" href="${link(next)}">próximo ›</a>` : ""}</div>${cause}
    <div class="grid g4">${stat("Duração", fmt(micros / 1000, 0) + " ms", `${fmt(micros / 50000, 1)}× o limite`, level(micros / 1000, 50, 200))}${stat("Quando", dur(offset), `tick #${fmt(tick, 0)}`)}${stat("GC por perto", near.length ? fmt(sum(near.map((g) => g.pauseMs)), 0) + " ms" : "nenhum", near.map((g) => esc(g.cause)).join(", "))}${row ? stat("Entidades", fmt(row[col("entities")], 0), `${fmt(row[col("chunks")], 0)} chunks · ${fmt(row[col("players")], 0)} jogadores`) : ""}</div>
    <div class="grid g2">${card("Ticks em volta", `<div id="q-ticks"></div>`, "40 antes, 20 depois")}${card("Segundos em volta", `<div id="q-line"></div>`)}</div>
    ${card("O que a thread principal fazia", th ? `<div id="q-bars"></div>` : empty(`Nenhuma amostra de CPU caiu neste tick${trace ? "" : " (só os 300 maiores picos guardam amostras)"}. Picos curtos podem ficar sem amostra; picos longos sem amostra costumam ser GC, disco ou espera por trava.`), th ? `${fmt(trace.samples, 0)} amostras durante o tick` : "")}${th ? treeCard("q-tree") : ""}`;
  const here = Math.min(40, tick);
  columns($("q-ticks"), around.map((us, i) => ({ label: "", name: i === here ? "este tick" : `${i > here ? "+" : ""}${i - here}`, value: us / 1000, color: css(i === here ? "--danger" : us > 50000 ? "--warn" : "--local-ink") })), { format: (v) => fmt(v, 1) + " ms" });
  line($("q-line"), rows.map((v) => v[0]), [{ name: "pior", values: rows.map((v) => v[col("msptMax")]), color: css("--c2") }, { name: "média", values: rows.map((v) => v[col("msptAvg")]), color: css("--local-ink") }], { unit: " ms", threshold: 50, marks: [{ x: at, label: "este pico", color: css("--danger") }] });
  if (th) { subjectBars($("q-bars"), r, th, 2); renderTree($("q-tree"), r, th); }
}

// ---------------------------------------------------------------- CPU by subject
/** Areas -> subjects -> methods. depth = how many levels of the heaviest one start open. */
function subjectBars(el, r, th, open = 1) {
  openBars(el, bySubject(r, th).map((a) => ({ label: a.name, value: a.value, color: css(a.color), kids: a.subjects.map((s) => ({
    label: s.subject.name, title: s.subject.what, value: s.value, help: () => explainSubject(r, th, s),
    kids: () => [...s.methods].map(([frame, value]) => { const [pkg, name] = splitFrame(r.frames[frame]); return { label: /^0x/.test(name) ? "função interna (lambda)" : name, title: pkg + name, value, pick: () => explainMethod(r, th, frame) }; }),
  })) })), { total: th.base || th.total[0], open, none: "Nenhuma amostra." });
}
/** What was created, by whose class it is. */
function allocationGroups(byClass) {
  const groups = new Map();
  for (const [c, b] of byClass) {
    const base = c.replace(/^\[+L?/, ""), g = /^\[+[BCDFIJSZ]$/.test(c) ? "Listas de números e textos (byte[], int[]…)" : ownerOfName(base);
    if (!groups.has(g)) groups.set(g, []);
    groups.get(g).push({ label: className(c), title: c, value: b });
  }
  return [...groups].map(([label, kids], i) => ({ label, kids, value: sum(kids.map((k) => k.value)), color: color(i) }));
}

// ---------------------------------------------------------------- call tree
const treeCard = (id, extra = "") => card("Árvore de chamadas", `<p class="muted small">Cada linha chamou as que estão dentro dela. <b>Total</b> inclui tudo o que ela chamou; <b>próprio</b> é só o que ela mesma fez. Clique em <b>?</b> para uma explicação.</p>
  <div class="tree"><div class="row head"><span>Método</span><span class="num">Total</span><span class="num">Próprio</span><span></span><span></span></div><div class="tree-body" id="${id}"></div></div>`, extra);
/** Calls that only pass the work on are joined into one line (first → … → last), unless every step is wanted. */
function renderTree(el, r, th, steps = false) {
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

// ---------------------------------------------------------------- names in plain words
export function className(c) {
  const arrays = { "[B": "byte[]", "[I": "int[]", "[J": "long[]", "[C": "char[]", "[S": "short[]", "[Z": "boolean[]", "[F": "float[]", "[D": "double[]" };
  if (arrays[c]) return arrays[c];
  const m = c.match(/^(\[+)(?:L(.+);|([BIJCSZFD]))$/);
  return m ? (m[2] ? simple(m[2]) : arrays["[" + m[3]].slice(0, -2)) + "[]".repeat(m[1].length) : simple(c);
}
function stageName(name) {
  const map = { levels: "Mundos", entities: "Entidades", blockEntities: "Blocos com função", chunkSource: "Chunks", connection: "Rede e comandos", players: "Jogadores", tick: "Tick", "send chunks": "Envio de chunks", checkDespawn: "Sumiço de mobs", raid: "Invasões", tickPending: "Atualizações agendadas", blockTicks: "Blocos agendados", fluidTicks: "Água e lava", weather: "Clima", "world border": "Borda do mundo", commandFunctions: "Funções", clocks: "Relógios", spawner: "Spawn de mobs", chunks: "Chunks", entityTracking: "Envio de entidades aos jogadores", broadcast: "Envio de blocos mudados", blockEvents: "Pistões e blocos de ação" };
  const w = name.match(/^ServerLevel\[(.+)\] (.+)$/);
  return w ? `Mundo ${w[1]}` : map[name] || name;
}
const GENERATION = { structure_starts: "Escolher estruturas", structure_references: "Ligar estruturas vizinhas", noise_biomes: "Calcular biomas", biomes: "Aplicar biomas", terrain: "Esculpir o terreno", noise: "Esculpir o terreno", surface: "Cobrir a superfície", carvers: "Cavernas", features: "Árvores, minérios e plantas", initialize_light: "Preparar a luz", light: "Iluminar", spawn: "Animais iniciais", full: "Finalizar" };
const TASKS = { TemptGoal: "Seguir comida na mão", RandomLookAroundGoal: "Olhar em volta", LookAtPlayerGoal: "Olhar para jogadores", WaterAvoidingRandomStrollGoal: "Passear", RandomStrollGoal: "Passear", FloatGoal: "Não afundar", FollowParentGoal: "Filhote segue os pais", BreedGoal: "Reproduzir", PanicGoal: "Fugir em pânico", NearestAttackableTargetGoal: "Procurar um alvo", HurtByTargetGoal: "Revidar ataque", MeleeAttackGoal: "Atacar de perto", ZombieAttackGoal: "Zumbi atacar", MoveToTargetSink: "Andar até o destino", LookAtTargetSink: "Olhar para o alvo", BehaviorBuilder$1: "Comportamentos curtos", RunOne: "Escolher uma ação", GateBehavior: "Escolher ações", PathFinder: "Calcular caminho", NearestLivingEntitySensor: "Ver quem está perto", PlayerSensor: "Ver jogadores", NearestItemSensor: "Ver itens", NearestBedSensor: "Procurar cama", HurtBySensor: "Sentir dano", VillagerHostilesSensor: "Ver perigos", VillagerBabiesSensor: "Ver bebês", SecondaryPoiSensor: "Ver plantações", GolemSensor: "Ver golens", AcquirePoi: "Procurar cama ou trabalho", EatBlockGoal: "Comer grama", AvoidEntityGoal: "Fugir de alguém", RestrictSunGoal: "Evitar o sol", FleeSunGoal: "Fugir do sol" };
const PACKETS = { level_chunk_with_light: "Chunks", light_update: "Luz", move_entity_pos: "Movimento de entidades", move_entity_pos_rot: "Movimento e giro de entidades", move_entity_rot: "Giro de entidades", entity_position_sync: "Posição de entidades", set_entity_motion: "Velocidade de entidades", rotate_head: "Giro da cabeça", set_entity_data: "Dados de entidades", add_entity: "Entidades aparecendo", remove_entities: "Entidades sumindo", update_attributes: "Atributos", block_update: "Bloco mudado", section_blocks_update: "Blocos mudados", block_entity_data: "Dados de blocos", keep_alive: "Manter conexão", system_chat: "Chat do sistema", player_chat: "Chat", set_time: "Hora do mundo", level_particles: "Partículas", sound: "Sons", move_player_pos: "Jogador andando", move_player_pos_rot: "Jogador andando e olhando", move_player_rot: "Jogador olhando", container_set_content: "Inventário", container_set_slot: "Espaço do inventário", update_recipes: "Receitas", commands: "Lista de comandos", update_advancements: "Conquistas", forget_level_chunk: "Descartar chunk", player_info_update: "Lista de jogadores", set_equipment: "Equipamentos" };

// ---------------------------------------------------------------- text for chat
function summaryText(r) {
  const f = facts(r);
  return [`Dream Profiler · ${idDate(r.id).toLocaleString("pt-BR")} · ${dur(r.meta.durationMs)}`, `Saúde ${f.health}/100 · TPS ${fmt(avg(column(r, "tps")), 2)} · MSPT ${fmt(f.mspt, 1)} ms (p99 ${fmt(r.ticks.percentiles.p99 / 1000, 1)}) · ${r.ticks.spikes.length} picos · ${fmt(avg(column(r, "entities")), 0)} entidades`, "",
    ...f.findings.filter((x) => x.level !== "good").slice(0, 10).map((x) => `${{ bad: "[grave]", warn: "[aviso]", info: "[info]" }[x.level]} ${x.title}: ${x.evidence}`)].join("\n");
}

// ---------------------------------------------------------------- search in the whole report
function searchIndex(r) {
  if (r.index) return r.index;
  const f = facts(r), t = f.t, out = [], add = (tab, label, sub, filter = label) => out.push({ tab, label, sub, filter, key: `${label} ${sub}`.toLowerCase() });
  for (const [id, [label]] of Object.entries(TABS)) add(id, label, "aba", "");
  for (const x of f.findings) add("diagnosis", x.title, "diagnóstico", "");
  if (t) {
    for (const w of t.worlds) { for (const e of w.entityTypes) add("entities", short(e[0]), `entidade · ${ms(f.per(e[1]))}`); for (const b of w.blockTypes) add("blocks", short(b[0]), `bloco · ${ms(f.per(b[1]))}`); }
    for (const p of f.plugins.values()) add("plugins", p.name, `plugin · ${ms(p.events + p.tasks)} por tick`);
    for (const l of t.listeners) add("plugins", l[1], `evento de ${l[0]}`);
    for (const p of t.network?.players || []) if (p.name) add("network", p.name, "jogador");
    for (const a of (t.ai || []).slice(0, 200)) add("ai", simple(a[2]), `IA de ${short(a[0])}`);
  }
  return (r.index = out);
}

// ---------------------------------------------------------------- shell
let currentFilter = { tab: "", text: "" };
export async function renderReport($app, r, parts, alive) {
  const want = OLD[parts[0]] || parts[0], tab = TABS[want] ? want : "overview", item = parts[0] === "spike" || tab === "spikes" ? parts[1] : "";
  const f = facts(r);
  await Promise.race([tuning(), new Promise((ok) => setTimeout(ok, 1500))]); // current settings, for the suggestions
  if (!alive()) return;
  resetGroups();
  closeExplain();
  const open = f.findings.filter((x) => x.level === "bad" || x.level === "warn").length, missing = (id) => !f.t && ["map", "entities", "blocks", "ai", "plugins", "chunks", "network"].includes(id);
  const badge = { diagnosis: open, spikes: r.ticks.spikes.length };
  if ($app.dataset.report !== r.id || !$("tab-body")) {
    $app.dataset.report = r.id;
    $app.innerHTML = `<div class="report-head"><div><div class="muted small">${r.meta.trigger ? "Lag gravado pela caixa-preta" : "Gravação"}</div><div class="rtitle">${idDate(r.id).toLocaleString("pt-BR")} · ${dur(r.meta.durationMs)}</div></div>
        <div class="head-tools"><div class="finder"><input class="search" id="find" type="search" placeholder="Buscar no relatório… ( / )" aria-label="Buscar no relatório" autocomplete="off"><div id="find-list" hidden></div></div><button class="btn" id="export" type="button">Exportar</button></div></div>
      <div class="shell"><nav class="side" aria-label="Partes do relatório">${GROUPS.map(([title, ids]) => `${title ? `<h3>${title}</h3>` : ""}${ids.map((id) => `<a href="#/r/${r.id}/${id}" data-tab="${id}" class="${missing(id) ? "off" : ""}">${TABS[id][0]}${badge[id] ? `<em class="${id === "diagnosis" && f.findings[0]?.level === "bad" ? "bad" : ""}">${badge[id]}</em>` : ""}</a>`).join("")}`).join("")}</nav><div id="tab-body"></div></div>`;
    $("export").addEventListener("click", () => download(r));
    bindFinder(r);
  }
  $app.querySelectorAll(".side a").forEach((a) => (a.dataset.tab === tab ? a.setAttribute("aria-current", "page") : a.removeAttribute("aria-current")));
  $app.querySelector(".side a[aria-current]")?.scrollIntoView({ block: "nearest", inline: "center" });
  const filter = currentFilter.tab === tab ? currentFilter.text : "";
  currentFilter = { tab: "", text: "" };
  const body = $("tab-body");
  body.innerHTML = `<h1 class="tab-title">${TABS[tab][0]}</h1><div class="stack" id="tab-content"></div>`;
  TABS[tab][1]($("tab-content"), r, { filter, item });
  scrollTo(0, 0);
}

function bindFinder(r) {
  const input = $("find"), list = $("find-list");
  let hits = [], at = 0;
  const draw = () => { list.hidden = !hits.length; list.innerHTML = hits.map((h, i) => `<button type="button" class="${i === at ? "on" : ""}" data-i="${i}">${esc(h.label)}<small>${esc(h.sub)}</small></button>`).join(""); };
  const go = (h) => { if (!h) return; currentFilter = { tab: h.tab, text: h.filter }; input.value = ""; hits = []; draw(); const hash = `#/r/${r.id}/${h.tab}`; if (location.hash === hash) dispatchEvent(new HashChangeEvent("hashchange")); else location.hash = hash; };
  input.addEventListener("input", () => { const q = input.value.trim().toLowerCase(), seen = new Set(); at = 0; hits = q ? searchIndex(r).filter((h) => h.key.includes(q) && !seen.has(h.tab + h.label) && seen.add(h.tab + h.label)).slice(0, 9) : []; draw(); });
  input.addEventListener("keydown", (e) => { if (e.key === "ArrowDown") at = Math.min(hits.length - 1, at + 1); else if (e.key === "ArrowUp") at = Math.max(0, at - 1); else if (e.key === "Enter") { go(hits[at]); return; } else if (e.key === "Escape") { hits = []; input.blur(); } else return; e.preventDefault(); draw(); });
  input.addEventListener("blur", () => setTimeout(() => { list.hidden = true; }, 150));
  list.addEventListener("pointerdown", (e) => { const b = e.target.closest("button"); if (b) { e.preventDefault(); go(hits[+b.dataset.i]); } });
}
document.addEventListener("keydown", (e) => { if (e.key === "/" && !/INPUT|SELECT|TEXTAREA/.test(document.activeElement?.tagName) && $("find")) { e.preventDefault(); $("find").focus(); } });

export function download(r) {
  const clean = { ...r }; delete clean.facts; delete clean.index; delete clean.owners;
  clean.threads = r.threads?.map(({ kids, ...th }) => th); // leaves out what the page calculated
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([JSON.stringify(clean)], { type: "application/json" }));
  a.download = `dream-profiler-${r.id}.json`;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}
void COLORS; void color;
