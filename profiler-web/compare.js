// Two reports side by side: did it get better?
import { esc, fmt, pct, avg, sum, idDate, column, css, card, table, splitFrame, short, pill, ms } from "./util.js";
import { line } from "./charts.js";
import { timeByOwner } from "./stacks.js";

const $ = (id) => document.getElementById(id);

export function renderCompare($app, a, b) {
  const minutes = (r) => Math.max(1 / 60, r.meta.durationMs / 60000), c = (r, k) => avg(column(r, k)), P = (k) => (r) => r.ticks.percentiles[k] / 1000;
  const metrics = [["TPS médio", (r) => c(r, "tps"), 2, true], ["Tempo por tick (ms)", (r) => r.ticks.avg / 1000, 2, false], ["95% dos ticks abaixo de (ms)", P("p95"), 1, false], ["99% dos ticks abaixo de (ms)", P("p99"), 1, false], ["Pior tick (ms)", P("max"), 0, false], ["Picos por minuto", (r) => r.ticks.spikes.length / minutes(r), 2, false],
    ["Pausas do GC (% do tempo)", (r) => (sum(r.gc.map((g) => g.pauseMs)) / Math.max(1, r.meta.durationMs)) * 100, 2, false], ["Memória média (MB)", (r) => c(r, "heapUsed") / 1048576, 0, false], ["Jogadores (média)", (r) => c(r, "players"), 1, null], ["Entidades (média)", (r) => c(r, "entities"), 0, null], ["Chunks (média)", (r) => c(r, "chunks"), 0, null]];
  const rows = metrics.map(([label, f, d, up]) => { const x = f(a), y = f(b), diff = x ? (y - x) / Math.abs(x) : 0, tone = up == null || Math.abs(diff) < 0.03 ? "" : (diff > 0) === up ? "good" : "bad"; return { label, x, y, d, diff, tone }; });
  const main = rows[1], load = rows.slice(8).filter((x) => Math.abs(x.diff) > 0.15).map((x) => x.label.replace(" (média)", "").toLowerCase());
  const verdict = Math.abs(main.diff) < 0.03 ? ["info", "O tempo por tick ficou igual"] : main.diff < 0 ? ["good", `Ficou ${pct(-main.diff, 0)} mais leve`] : ["bad", `Ficou ${pct(main.diff, 0)} mais pesado`];
  const thread = (r) => r.threads.find((t) => t.name === "Server thread");
  const merge = (f) => { const x = f(a), y = f(b); return [...new Set([...x.keys(), ...y.keys()])].map((k) => [k, x.get(k) || 0, y.get(k) || 0]); };
  const methods = merge((r) => { const th = thread(r), m = new Map(); if (th) for (let i = 1; i < th.frame.length; i++) if (th.self[i]) m.set(r.frames[th.frame[i]], (m.get(r.frames[th.frame[i]]) || 0) + th.self[i] / th.samples); return m; });
  const owners = merge((r) => { const th = thread(r); return new Map(th ? timeByOwner(r, th).map((o) => [o.name, o.samples / th.samples]) : []); });
  const exact = a.timings?.sampledTicks && b.timings?.sampledTicks;
  const things = exact ? merge((r) => { const m = new Map(); for (const w of r.timings.worlds) for (const [type, nanos] of [...w.entityTypes, ...w.blockTypes]) m.set(short(type), (m.get(short(type)) || 0) + nanos / 1e6 / r.timings.sampledTicks); return m; }) : [];
  const title = (r) => `<a href="#/r/${r.id}">${idDate(r.id).toLocaleString("pt-BR")}</a>`;
  $app.innerHTML = `<div class="report-head"><div><div class="muted small">Comparação: antes → depois</div><div class="rtitle">${title(a)} → ${title(b)}</div></div><a class="btn" href="#/c/${b.id}/${a.id}">Inverter</a></div>
    <div class="stack"><div class="finding ${verdict[0]}"><span class="dot" aria-hidden="true">${{ good: "✓", bad: "!", info: "i" }[verdict[0]]}</span><div><div class="ftitle">${verdict[1]}</div><div class="muted">De ${fmt(main.x, 2)} para ${fmt(main.y, 2)} ms por tick. Diferenças abaixo de 3% são ruído.${load.length ? ` <b>Atenção:</b> a carga também mudou (${load.join(", ")}), então parte da diferença vem daí.` : " A carga foi parecida nas duas gravações."}</div></div></div>
    <div class="grid g2">${card("Números", `<table><tr><th>Medida</th><th class="num">Antes</th><th class="num">Depois</th><th class="num">Diferença</th></tr>${rows.map((x) => `<tr><td>${x.label}</td><td class="num">${fmt(x.x, x.d)}</td><td class="num">${fmt(x.y, x.d)}</td><td class="num">${pill((x.diff > 0 ? "+" : "") + pct(x.diff), x.tone)}</td></tr>`).join("")}</table>`)}
      <div class="stack">${card("Tempo por tick: antes", `<div id="x-a"></div>`)}${card("Tempo por tick: depois", `<div id="x-b"></div>`)}</div></div>
    ${exact ? card("Entidades e blocos que mudaram", `<div id="x-things"></div>`, "tempo por tick, medição exata") : ""}
    <div class="grid g2">${card("Plugins e componentes", `<div id="x-owners"></div>`, "parte da thread principal")}${card("Métodos que mais mudaram", `<div id="x-methods"></div>`, "parte da thread principal")}</div></div>`;
  const top = Math.max(60, Math.min(400, Math.max(a.ticks.percentiles.p99, b.ticks.percentiles.p99) / 900));
  for (const [id, r] of [["x-a", a], ["x-b", b]]) line($(id), column(r, "t"), [{ name: "pior do segundo", values: column(r, "msptMax"), color: css("--c2") }, { name: "média", values: column(r, "msptAvg"), color: css("--local-ink") }], { unit: " ms", threshold: 50, max: top, height: 150 });
  const points = (v) => pill(`${v > 0 ? "+" : ""}${fmt(v * 100, 1)} p.p.`, Math.abs(v) < 0.01 ? "" : v < 0 ? "good" : "bad");
  const cols = (label, name, show, change) => [{ label, value: (v) => v[0], html: name }, { label: "Antes", num: 1, value: (v) => v[1], html: (v) => show(v[1]) }, { label: "Depois", num: 1, value: (v) => v[2], html: (v) => show(v[2]) }, { label: "Mudança", num: 1, value: (v) => Math.abs(v[2] - v[1]), html: (v) => change(v[2] - v[1]) }];
  table($("x-owners"), cols("Quem", (v) => esc(v[0]), pct, points), owners, { sort: 3 });
  table($("x-methods"), cols("Método", (v) => { const [p, n] = splitFrame(v[0]); return `<span class="mono name"><span class="muted">${esc(p)}</span>${esc(n)}</span>`; }, pct, points), methods, { sort: 3, limit: 15 });
  if (exact) table($("x-things"), cols("Tipo", (v) => esc(v[0]), ms, (v) => pill(`${v > 0 ? "+" : "−"}${ms(Math.abs(v))}`, Math.abs(v) < 0.05 ? "" : v < 0 ? "good" : "bad")), things, { sort: 3, limit: 15 });
}
