// Plugins tab: all of them in one table, and one page per plugin that says what it is and what it does.
import { esc, fmt, pct, sum, ms, ns, css, level, simple, column, card, stat, pill, empty, table } from "./util.js";
import { line, bars } from "./charts.js";
import { openBars } from "./bars.js";
import { onlyPlugin, pluginsOf } from "./stacks.js";
import { subjectBars } from "./cpu.js";
import { authorPanel } from "./author.js";
import { eventsOf, callersOf, eventName } from "./events.js";
import { commandsOf } from "./commands.js";
import { waitsOf, KINDS } from "./blocking.js";

const $ = (id) => document.getElementById(id);
const SERVER = "Server thread";

/** Numbers of every plugin, installed or only measured. */
export function pluginList(r) {
  if (r.pluginNumbers) return r.pluginNumbers;
  const t = r.timings?.sampledTicks ? r.timings : null, per = (v) => v / 1e6 / t.sampledTicks, map = new Map(), minutes = Math.max(1 / 60, r.meta.durationMs / 60000);
  const get = (name) => { if (!map.has(name)) map.set(name, { name, info: r.plugins.find((p) => p.name === name) || null, events: 0, tasks: 0, async: 0, cpu: 0, other: 0 }); return map.get(name); };
  for (const p of r.plugins) get(p.name);
  if (t) {
    for (const l of t.listeners) get(l[0]).events += per(l[4]);
    for (const k of t.tasks) get(k[0]).tasks += per(k[2]);
    for (const k of t.asyncTasks || []) get(k[0]).async += k[5] / 1e9 / minutes;
    for (const l of t.asyncListeners || []) get(l[0]).async += l[4] / 1e9 / minutes;
  }
  for (const th of r.threads) for (const [name, v] of pluginsOf(r, th)) { const p = get(name); if (th.name === SERVER) p.cpu = v / Math.max(1, th.total[0]); else p.other += v; }
  return (r.pluginNumbers = [...map.values()].sort((a, b) => b.events + b.tasks + b.cpu / 1e3 - a.events - a.tasks - a.cpu / 1e3));
}

export function renderPlugins(el, r, o) {
  if (o.item) { renderPlugin(el, r, decodeURIComponent(o.item)); return; }
  const list = pluginList(r), t = r.timings?.sampledTicks ? r.timings : null, mspt = Math.max(0.001, r.ticks.avg / 1000), main = sum(list.map((p) => p.events + p.tasks)), top = list[0];
  if (!list.length) { el.innerHTML = empty("Nenhum plugin instalado."); return; }
  el.innerHTML = `<div class="grid g4">${stat("Plugins no tick", t ? ms(main) : "–", t ? `${pct(main / mspt)} do tick` : "sem medição exata", t ? level(main / mspt, 0.1, 0.25) : "")}${stat("O mais pesado", top && (top.events + top.tasks || top.cpu) ? esc(top.name) : "–", t && top ? `${ms(top.events + top.tasks)} por tick` : "")}${stat("Trabalho assíncrono", fmt(sum(list.map((p) => p.async)), 2) + " s/min", "fora da thread principal")}${stat("Instalados", fmt(r.plugins.length, 0), `${r.plugins.filter((p) => !p.enabled).length || "nenhum"} desativado${r.plugins.filter((p) => !p.enabled).length > 1 ? "s" : ""}`)}</div>
    ${card("No tick", `<div id="p-main"></div>`, "causa lag direto · clique para abrir o plugin")}${card("Todos os plugins", `<div id="p-all"></div>`, "clique para ver o que cada um faz")}`;
  const parts = [{ name: "eventos", color: css("--c1") }, { name: "tarefas", color: css("--c2") }], open = (p) => { location.hash = `#/r/${r.id}/plugins/${encodeURIComponent(p.name)}`; };
  bars($("p-main"), list.map((p) => ({ label: p.name, href: `#/r/${r.id}/plugins/${encodeURIComponent(p.name)}`, parts: [{ ...parts[0], value: p.events }, { ...parts[1], value: p.tasks }] })), { format: ms, legend: parts });
  table($("p-all"), [{ label: "Plugin", value: (p) => `${p.name} ${p.info?.description || ""}`, html: (p) => `<b>${esc(p.name)}</b> <small class="muted">${esc(p.info?.version || "")}</small>${p.info && !p.info.enabled ? " " + pill("desativado", "bad") : ""}<div class="muted small clip">${esc(p.info?.description || "")}</div>` },
    { label: "Por tick", num: 1, value: (p) => p.events + p.tasks, html: (p) => (t ? ms(p.events + p.tasks) : "–") }, { label: "Eventos", num: 1, value: (p) => p.events, html: (p) => (p.events ? ms(p.events) : "") }, { label: "Tarefas", num: 1, value: (p) => p.tasks, html: (p) => (p.tasks ? ms(p.tasks) : "") },
    { label: "CPU principal", num: 1, value: (p) => p.cpu, html: (p) => (p.cpu ? pct(p.cpu, 2) : "") }, { label: "Assíncrono", num: 1, value: (p) => p.async, html: (p) => (p.async >= 0.005 ? fmt(p.async, 2) + " s/min" : "") }, { label: "Escutas", num: 1, value: (p) => p.info?.listeners ?? -1, html: (p) => p.info?.listeners ?? "–" }], list, { sort: 1, limit: 60, filter: o.filter, search: "Filtrar plugin…", onRow: open });
}

/** Short sentences about what the plugin did, most expensive first. */
export function doings(r, p) {
  const t = r.timings?.sampledTicks ? r.timings : null, out = [], per = (v) => ms(v / 1e6 / t.sampledTicks);
  if (!t) return out;
  const add = (cost, text) => out.push([cost, text]);
  for (const e of eventsOf(r)) {
    const mine = e.listeners.filter((l) => l.plugin === p.name), v = sum(mine.map((l) => l.nanos)), cancels = sum(mine.map((l) => l.cancels || 0));
    if (mine.length && !e.async) add(v, `Reage a <a href="#/r/${r.id}/events/${encodeURIComponent(e.key)}">${esc(e.name)}</a>${eventName(e.name) ? ` (${esc(eventName(e.name).toLowerCase())})` : ""}: ${per(v)} por tick${e.perSecond ? `, ${fmt(e.perSecond, e.perSecond < 10 ? 1 : 0)} vezes por segundo` : ""}${cancels ? `; cancelou ${fmt(cancels, 0)} vezes` : ""}.`);
  }
  for (const k of t.tasks.filter((x) => x[0] === p.name)) add(k[2], `Roda a tarefa <span class="mono">${esc(simple(k[1]))}</span> ${fmt(k[3] / t.sampledTicks, 1)} vez${k[3] / t.sampledTicks >= 2 ? "es" : ""} por tick: ${per(k[2])}.`);
  return out.sort((a, b) => b[0] - a[0]).map((x) => x[1]);
}

function renderPlugin(el, r, name) {
  const p = pluginList(r).find((x) => x.name === name), back = `<a class="btn" href="#/r/${r.id}/plugins">‹ Todos os plugins</a>`;
  if (!p) { el.innerHTML = `<div class="tools">${back}</div>${empty(`O plugin ${esc(name)} não está nesta gravação.`)}`; return; }
  const i = p.info || {}, t = r.timings?.sampledTicks ? r.timings : null, mspt = Math.max(0.001, r.ticks.avg / 1000), per = (v) => v / 1e6 / t.sampledTicks, server = r.threads.find((x) => x.name === SERVER), only = server && p.cpu ? onlyPlugin(r, server, name) : null;
  const needs = r.plugins.filter((x) => x.depend?.includes(name)).map((x) => x.name), soft = r.plugins.filter((x) => x.softDepend?.includes(name)).map((x) => x.name), link = (x) => (r.plugins.some((y) => y.name === x) ? `<a href="#/r/${r.id}/plugins/${encodeURIComponent(x)}">${esc(x)}</a>` : `<span class="muted">${esc(x)} (não instalado)</span>`);
  const site = /^https?:\/\//i.test(i.website || "") ? i.website : "", events = t ? eventsOf(r) : [], mine = events.filter((e) => e.listeners.some((l) => l.plugin === name)), cost = p.events + p.tasks, acts = doings(r, p);
  const fires = events.map((e) => [e, sum(callersOf(e).filter((c) => c.plugin === name).map((c) => c.value))]).filter(([, v]) => v > 0), series = t?.pluginSeconds?.find((x) => x[0] === name);
  const main = t ? t.tasks.filter((k) => k[0] === name) : [], later = t ? (t.asyncTasks || []).filter((k) => k[0] === name) : [], minutes = r.meta.durationMs / 60000, ranked = pluginList(r).filter((x) => x.events + x.tasks > 0), place = ranked.sort((a, b) => b.events + b.tasks - a.events - a.tasks).indexOf(p) + 1;
  const commands = commandsOf(r).filter((c) => c.plugin === name), waits = waitsOf(r).filter((w) => w.plugin === name);
  const ran = new Set(mine.flatMap((e) => e.listeners.filter((l) => l.plugin === name).map((l) => l.type + l.priority + e.name)));
  el.innerHTML = `<div class="tools">${back}<span class="grow"></span>${only ? `<button class="btn" type="button" id="g-author">Copiar para o autor</button><button class="btn" type="button" id="g-cpu">Ver na aba CPU</button>` : ""}</div>
    <div class="card"><h2 class="event-title">${esc(name)} <small class="muted">${esc(i.version || "")}</small> ${p.info ? pill(i.enabled ? "ativo" : "desativado", i.enabled ? "good" : "bad") : ""}</h2>${i.description ? `<p>${esc(i.description)}</p>` : ""}
      <table class="kv">${[["Autores", (i.authors || []).map(esc).join(", ")], ["Site", site ? `<a href="${esc(site)}" target="_blank" rel="noopener noreferrer">${esc(site)}</a>` : esc(i.website || "")], ["Precisa de", (i.depend || []).map(link).join(", ")], ["Usa se houver", (i.softDepend || []).map(link).join(", ")], ["Quem precisa dele", [...needs.map(link), ...soft.map((x) => link(x) + ` <span class="muted">(opcional)</span>`)].join(", ")], ["Comandos", (i.commands || []).map((c) => `<code>/${esc(c)}</code>`).join(" ")], ["Classe principal", `<span class="mono">${esc(i.main || "")}</span>`]].filter(([, v]) => v).map(([k, v]) => `<tr><td class="muted">${k}</td><td>${v}</td></tr>`).join("")}</table></div>
    <div class="grid g4">${stat("No tick", t ? ms(cost) : "–", t ? `${pct(cost / mspt, 2)} do tick${place ? ` · ${place}º de ${ranked.length}` : ""}` : "sem medição exata", t ? level(cost / mspt, 0.03, 0.1) : "")}${stat("CPU da thread principal", pct(p.cpu, 2), only ? `${fmt(only.total[0], 0)} amostras, com o que ele pede ao servidor` : "nenhuma amostra")}${stat("Assíncrono", fmt(p.async, 2) + " s/min", "fora da thread principal")}${stat("Registrado", i.listeners != null ? `${fmt(i.listeners, 0)} escutas` : "–", i.pendingTasks ? `${fmt(i.pendingTasks[0] + i.pendingTasks[1], 0)} tarefas agendadas${i.chunkTickets ? ` · segura ${fmt(i.chunkTickets, 0)} chunks` : ""}` : "", i.chunkTickets > 200 ? "warn" : "")}</div>
    ${card("O que ele está fazendo", acts.length ? `<ol class="doings">${acts.slice(0, 8).map((x) => `<li>${x}</li>`).join("")}</ol>${i.chunkTickets ? `<p>Mantém <b>${fmt(i.chunkTickets, 0)} chunks</b> sempre carregados.</p>` : ""}` : empty(t ? "Nada na thread principal durante os ticks medidos." : "Este relatório não tem medição exata."), acts.length > 8 ? `os 8 maiores de ${acts.length}` : "do mais caro ao mais barato")}
    ${waits.length ? `<div class="finding warn"><span class="dot" aria-hidden="true">!</span><div><div class="ftitle">Faz a thread principal esperar</div><div class="muted">${waits.slice(0, 3).map((w) => `${KINDS[w.kind][0]}: ${ms(w.total)} em ${fmt(w.count, 0)} ${w.count === 1 ? "vez" : "vezes"}`).join("; ")}.</div><div class="factions"><a class="btn tiny" href="#/r/${r.id}/waits">Ver onde e como resolver</a></div></div></div>` : ""}${commands.length ? card("Comandos usados", `<div id="g-commands"></div>`, "tempo de cada um") : ""}
    ${series ? card("Custo ao longo do tempo", `<div id="g-line"></div>`, "eventos e tarefas, por tick") : ""}
    <div class="grid g2">${card("Eventos que ele escuta", `<div id="g-events"></div>`, "clique para ver o código")}${card("Onde gasta a CPU", only ? `<div id="g-cpu-bars"></div>` : empty("Nenhuma amostra na thread principal."), "por assunto, parte da thread")}</div>
    <div class="grid g2">${card("Tarefas", `<div id="g-tasks"></div>`, "na thread principal e fora dela")}${card("Eventos que ele provoca", `<div id="g-fires"></div>`, "direta ou indiretamente")}</div>
    ${p.other ? card("Outras threads", `<div id="g-threads"></div>`, "amostras de CPU que passam pelo plugin") : ""}${i.handlers?.length ? card("Tudo o que ele registrou", `<div id="g-all"></div>`, `${fmt(i.handlers.length, 0)} métodos`) : ""}`;
  if (commands.length) bars($("g-commands"), commands.map((c) => ({ label: c.name, sub: `${fmt(c.calls, 0)}×, pior ${ms(c.max)}`, parts: [{ value: c.total, color: css("--c7") }] })), { format: ms });
  if (series) {
    const x = column(r, "t"), values = x.map((_, k) => (k < series[1] ? 0 : series[2][k - series[1]] >= 0 ? series[2][k - series[1]] / 1000 : null));
    line($("g-line"), x, [{ name, values, color: css("--c1") }], { unit: " ms", area: true, height: 160 });
  }
  if (t) openBars($("g-events"), mine.filter((e) => !e.async).map((e) => { const ls = e.listeners.filter((l) => l.plugin === name); return { label: e.name, sub: eventName(e.name), value: per(sum(ls.map((l) => l.nanos))), color: css("--c1"), kids: ls.map((l) => ({ label: simple(l.type), sub: `${l.priority.toLowerCase()} · ${ns(l.nanos / Math.max(1, l.calls))} cada`, title: l.type, value: per(l.nanos), pick: () => { location.hash = `#/r/${r.id}/events/${encodeURIComponent(e.key)}`; } })) }; }), { format: ms, open: 0, none: "Nenhum evento dele rodou nos ticks medidos." }); else $("g-events").innerHTML = empty("Sem medição exata.");
  if (only) {
    subjectBars($("g-cpu-bars"), r, only, 1);
    $("g-author").addEventListener("click", () => authorPanel(r, only, name, { range: null, mspt, server: true }));
    $("g-cpu").addEventListener("click", () => el.dispatchEvent(new CustomEvent("open-tab", { bubbles: true, detail: { tab: "cpu", filter: name } })));
  }
  table($("g-tasks"), [{ label: "Tarefa", value: (k) => simple(k[1]), html: (k) => `<span title="${esc(k[1])}">${esc(simple(k[1]))}</span>`, cls: "mono name" }, { label: "Onde", value: (k) => (k.async ? "fora" : "principal"), html: (k) => pill(k.async ? "assíncrona" : "principal", k.async ? "" : "warn") }, { label: "Custo", num: 1, value: (k) => k[2], html: (k) => (k.async ? `${fmt(k[5] / 1e9 / minutes, 2)} s/min` : `${ms(per(k[2]))}/tick`) }, { label: "Cada vez", num: 1, value: (k) => k[2] / Math.max(1, k[3]), html: (k) => ns(k[2] / Math.max(1, k[3])) }, { label: "Pior", num: 1, value: (k) => k[4], html: (k) => ns(k[4]) }], [...main, ...later.map((k) => Object.assign([...k], { async: true }))], { sort: 2, search: "", empty: "Nenhuma tarefa rodou." });
  if (fires.length) bars($("g-fires"), fires.map(([e, v]) => ({ label: e.name, sub: eventName(e.name), tip: `${pct(v, 0)} de todos os ${e.name}`, href: `#/r/${r.id}/events/${encodeURIComponent(e.key)}`, parts: [{ value: (e.perSecond || 0) * v, color: css("--c6") }] })), { format: (v) => fmt(v, v < 10 ? 1 : 0) + "/s" });
  else $("g-fires").innerHTML = empty(t?.events ? "Nenhum evento veio do código dele." : "Só gravações da versão nova guardam isto.");
  if (p.other) bars($("g-threads"), r.threads.filter((th) => th.name !== SERVER).map((th) => ({ label: th.name, parts: [{ value: (pluginsOf(r, th).find((x) => x[0] === name) || [0, 0])[1] / Math.max(1, th.total[0]), color: css("--c3") }] })), { format: (v) => pct(v, 1) + " da thread" });
  if (i.handlers?.length) table($("g-all"), [{ label: "Evento", value: (h) => `${h[0]} ${eventName(h[0])}`, html: (h) => `<a href="#/r/${r.id}/events/${encodeURIComponent(h[0])}">${esc(h[0])}</a> <small class="muted">${esc(eventName(h[0]))}</small>` }, { label: "Código", value: (h) => `${simple(h[1])}.${h[2]}`, cls: "mono name" }, { label: "Prioridade", value: (h) => h[3].toLowerCase() }, { label: "Pula cancelados", value: (h) => (h[4] ? "sim" : "não") }, { label: "Rodou", value: (h) => (ran.has(h[1] + h[3] + h[0]) ? "sim" : "não"), html: (h) => (ran.has(h[1] + h[3] + h[0]) ? pill("sim", "good") : pill("não")) }], i.handlers, { sort: 0, limit: 15, search: "Filtrar evento ou código…" });
}
