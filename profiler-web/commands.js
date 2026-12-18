// Commands tab: time of every command, by plugin and by who used it.
import { esc, fmt, sum, ms, level, card, stat, empty, table } from "./util.js";
import { color } from "./charts.js";
import { openBars } from "./bars.js";

const $ = (id) => document.getElementById(id);
const WHO = { "[console]": "Console", "[rcon]": "RCON", "[command-block]": "Blocos de comando", "[entity]": "Entidades", "[other]": "Outros (funções, plugins)" };
export const who = (name) => WHO[name] || name;

/** [{ name, plugin, total ms, calls, max ms, senders: [{ name, total, calls, max }] }] */
export const commandsOf = (r) => (r.timings?.commands || []).map(([name, plugin, nanos, calls, max, senders]) => ({ name: name === "?" ? "(comandos que não existem)" : "/" + name, plugin: plugin || "Minecraft e Paper", total: nanos / 1e6, calls, max: max / 1e6, senders: senders.map(([n, v, c, m]) => ({ name: who(n), raw: n, total: v / 1e6, calls: c, max: m / 1e6 })) }));

export function renderCommands(el, r, o) {
  if (!r.timings?.sampledTicks) { el.innerHTML = empty("Este relatório não tem medição exata. Grave com <code>/dream profiler start</code>."); return; }
  if (!r.timings.commands) { el.innerHTML = empty("Esta gravação é de uma versão anterior, que não media comandos. Grave outra."); return; }
  const list = commandsOf(r), minutes = Math.max(1 / 60, r.meta.durationMs / 60000), calls = sum(list.map((c) => c.calls)), total = sum(list.map((c) => c.total)), worst = [...list].sort((a, b) => b.max - a.max)[0];
  if (!list.length) { el.innerHTML = empty("Ninguém usou comandos durante a gravação."); return; }
  const blocks = list.flatMap((c) => c.senders).filter((s) => s.raw === "[command-block]"), repeated = sum(blocks.map((s) => s.calls)) / minutes;
  el.innerHTML = `<div class="grid g4">${stat("Comandos usados", fmt(calls, 0), `${fmt(calls / minutes, 0)} por minuto`)}${stat("Tempo total", ms(total), `${fmt(total / minutes, 1)} ms por minuto, na thread principal`)}${stat("O mais demorado", esc(worst.name), `${ms(worst.max)} de uma vez só`, level(worst.max, 10, 50))}${stat("Blocos de comando", repeated ? fmt(repeated, 0) + "/min" : "nenhum", repeated ? `${ms(sum(blocks.map((s) => s.total)))} no total` : "", level(repeated, 200, 2000))}</div>
    ${card("Onde os comandos gastam tempo", `<div id="m-bars"></div>`, "plugin, comando e quem usou")}${card("Todos os comandos", `<div id="m-table"></div>`)}
    <p class="muted small">Só o nome do comando é guardado, nunca o que foi escrito depois dele. Um comando que teleporta ou troca muitos blocos inclui esse trabalho. O que o plugin faz depois, em tarefas, não entra.</p>`;
  const plugins = new Map();
  for (const c of list) { if (!plugins.has(c.plugin)) plugins.set(c.plugin, []); plugins.get(c.plugin).push(c); }
  openBars($("m-bars"), [...plugins].map(([label, cs], i) => ({ label, sub: `${fmt(sum(cs.map((c) => c.calls)), 0)} usos`, value: sum(cs.map((c) => c.total)), color: color(i), kids: cs.map((c) => ({ label: c.name, sub: `${fmt(c.calls, 0)}×, ${ms(c.total / c.calls)} cada`, value: c.total, kids: c.senders.map((s) => ({ label: s.name, sub: `${fmt(s.calls, 0)}×`, value: s.total })) })) })), { format: ms, open: 1 });
  table($("m-table"), [{ label: "Comando", value: (c) => c.name, html: (c) => `<b>${esc(c.name)}</b>` }, { label: "Plugin", value: (c) => c.plugin }, { label: "Usos", num: 1, value: (c) => c.calls, html: (c) => fmt(c.calls, 0) }, { label: "Cada vez", num: 1, value: (c) => c.total / c.calls, html: (c) => ms(c.total / c.calls) }, { label: "Pior", num: 1, value: (c) => c.max, html: (c) => ms(c.max) }, { label: "Total", num: 1, value: (c) => c.total, html: (c) => ms(c.total) },
    { label: "Quem mais usou", value: (c) => c.senders.map((s) => s.name).join(", "), html: (c) => { const s = [...c.senders].sort((a, b) => b.calls - a.calls); return `${esc(s[0].name)} <small class="muted">${fmt(s[0].calls, 0)}×${s.length > 1 ? `, e mais ${s.length - 1}` : ""}</small>`; } }], list, { sort: 5, filter: o.filter, search: "Filtrar comando, plugin ou jogador…" });
}
