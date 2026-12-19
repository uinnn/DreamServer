// Players tab: what each player costs. A chunk is charged to the players whose simulation distance reached it, in
// proportion to the time they spent near it.
import { esc, fmt, pct, sum, ms, css, level, short, bytes, tpCommand, card, stat, pill, empty, copyButton, table } from "./util.js";
import { openBars } from "./bars.js";
import { hotChunks } from "./diagnose.js";

const $ = (id) => document.getElementById(id);

/** { players: [{ name, shared, alone, types, commands, ... }], nobody (ms per tick near no one), moments } */
export function playerCosts(r) {
  if (r.playerCosts) return r.playerCosts;
  const t = r.timings, reach = Math.max(2, r.meta.simulationDistance || 10) + 1, n = Math.max(1, t.sampledTicks);
  const players = (t.network?.players || []).filter((p) => p.name).map((p) => ({ ...p, shared: 0, alone: 0, entities: 0, parts: new Map(), commands: 0, calls: 0, spots: p.trail?.length ? p.trail : [[p.world, p.x >> 4, p.z >> 4, Math.max(1, p.seconds)]] }));
  // places grouped in squares of 8 chunks: near ones are found without looking at all of them
  const grid = new Map();
  players.forEach((p, i) => p.spots.forEach(([world, x, z, s]) => { const k = `${world}|${x >> 3}|${z >> 3}`; if (!grid.has(k)) grid.set(k, []); grid.get(k).push([i, x, z, s]); }));
  let nobody = 0;
  for (const c of hotChunks(r)) {
    const near = new Map();
    for (let gx = (c.x - reach) >> 3; gx <= (c.x + reach) >> 3; gx++) for (let gz = (c.z - reach) >> 3; gz <= (c.z + reach) >> 3; gz++)
      for (const [i, x, z, s] of grid.get(`${c.world}|${gx}|${gz}`) || []) if (Math.abs(x - c.x) <= reach && Math.abs(z - c.z) <= reach) near.set(i, (near.get(i) || 0) + s);
    const all = sum([...near.values()]);
    if (!all) { nobody += c.ms; continue; }
    for (const [i, w] of near) {
      const p = players[i], v = (c.ms * w) / all;
      p.shared += v; p.entities += (c.entities * w) / all;
      if (near.size === 1) p.alone += c.ms;
      for (const [type, nanos] of c.types) p.parts.set(type, (p.parts.get(type) || 0) + ((nanos / 1e6 / n) * w) / all);
    }
  }
  for (const [, , , , , senders] of t.commands || []) for (const [name, nanos, calls] of senders) { const p = players.find((x) => x.name === name); if (p) { p.commands += nanos / 1e6; p.calls += calls; } }
  return (r.playerCosts = { players: players.sort((a, b) => b.shared - a.shared), nobody, reach, trail: players.some((p) => p.trail?.length) });
}

export function renderPlayers(el, r, o) {
  if (!r.timings?.sampledTicks) { el.innerHTML = empty("Este relatório não tem medição exata. Grave com <code>/dream profiler start</code>."); return; }
  const { players, nobody, reach, trail } = playerCosts(r), mspt = Math.max(0.001, r.ticks.avg / 1000), total = sum(players.map((p) => p.shared)), top = players[0], seconds = (p) => Math.max(1, p.seconds);
  if (!players.length) { el.innerHTML = empty("Nenhum jogador estava conectado durante a gravação."); return; }
  el.innerHTML = `<div class="grid g4">${stat("Mundo em volta dos jogadores", ms(total), `${pct(total / mspt)} do tick`)}${stat("Em média, cada um", ms(total / players.length), `${players.length} ${players.length === 1 ? "jogador" : "jogadores"}`)}${stat("Quem mais pesa", esc(top.name), `${ms(top.shared)} por tick`, players.length > 2 ? level(top.shared / Math.max(1e-9, total / players.length), 2, 4) : "")}${stat("Longe de todos", ms(nobody), "chunks que funcionam sem ninguém por perto", level(nobody / mspt, 0.1, 0.3))}</div>
    ${trail ? "" : `<p class="muted">Gravação de uma versão anterior: só a última posição de cada jogador é conhecida. Quem andou bastante aparece com valores errados.</p>`}
    ${card("Quanto cada jogador custa", `<div id="l-bars"></div>`, "clique para ver o que há em volta dele")}${card("Todos os jogadores", `<div id="l-table"></div>`)}
    <p class="muted small">O custo é o dos mobs e blocos com função a até ${reach} chunks do jogador. Quando vários estão perto do mesmo chunk, ele é dividido pelo tempo que cada um passou ali. <b>Só dele</b> é o que sumiria se ele saísse. Um valor alto quase sempre é uma farm, não culpa do jogador. Chunks, spawn de mobs e plugins não entram.</p>`;
  openBars($("l-bars"), players.map((p) => ({ label: p.name, sub: `${fmt(p.entities, 0)} entidades em volta`, value: p.shared, color: css("--c4"), kids: [...p.parts].map(([type, v]) => ({ label: short(type), value: v })) })), { format: ms, total: mspt, open: players.length < 4 ? 1 : 0, none: "Nada em volta dos jogadores custou tempo." });
  table($("l-table"), [{ label: "Jogador", value: (p) => p.name, html: (p) => `<b>${esc(p.name)}</b>` }, { label: "Por tick", num: 1, value: (p) => p.shared, html: (p) => ms(p.shared) }, { label: "Só dele", num: 1, value: (p) => p.alone, html: (p) => ms(p.alone) }, { label: "O que pesa", value: (p) => [...p.parts].sort((a, b) => b[1] - a[1]).slice(0, 3).map((x) => short(x[0])).join(", ") },
    { label: "Comandos", num: 1, value: (p) => p.commands, html: (p) => (p.calls ? `${fmt(p.calls, 0)}× · ${ms(p.commands)}` : "") }, { label: "Recebe", num: 1, value: (p) => p.out[1] / seconds(p), html: (p) => bytes(p.out[1] / seconds(p)) + "/s" }, { label: "Envia", num: 1, value: (p) => p.in[0] / seconds(p), html: (p) => pill(`${fmt(p.in[0] / seconds(p), 0)} pac./s`, p.in[0] / seconds(p) > 150 ? "bad" : "") },
    { label: "Andou por", num: 1, value: (p) => p.trail?.length || 0, html: (p) => (p.trail?.length ? fmt(p.trail.length, 0) + " chunks" : "–") }, { label: "", value: () => "", html: (p) => copyButton(tpCommand(p.world, p.x, 100, p.z), "tp") }], players, { sort: 1, filter: o.filter, search: "Filtrar jogador…" });
}
