// History page: minutes and events kept by the server (profiler.history), with trend diagnostics.
import { esc, fmt, pct, css, card, stat, level } from "./util.js";
import { line, columns } from "./charts.js";
import { api, apiText } from "./net.js";
import { parseMinutes, parseEvents, trends, describeEvent, isLag } from "./trends.js";

const RANGES = [["1", "24 horas"], ["7", "7 dias"], ["30", "30 dias"]];
const DAY = 86400e3;

/** Joins minutes into at most ~500 points; an empty stretch becomes a gap in the line. */
export function buckets(minutes, from, to) {
  const size = Math.max(60000, Math.ceil((to - from) / 500 / 60000) * 60000);
  const out = [];
  let i = 0;
  for (let t = Math.floor(from / size) * size; t < to; t += size) {
    const b = [];
    while (i < minutes.length && minutes[i].t < t + size) { if (minutes[i].t >= t) b.push(minutes[i]); i++; }
    if (!b.length) { if (out.length && out[out.length - 1].tps != null) out.push({ t, tps: null, tpsMin: null, mspt: null, msptMax: null, heapAvg: null, heapMin: null, players: null, entities: null, chunks: null }); continue; }
    const seconds = b.reduce((a, m) => a + m.seconds, 0) || 1;
    const avg = (k) => b.reduce((a, m) => a + m[k] * m.seconds, 0) / seconds;
    out.push({ t, tps: avg("tps"), tpsMin: Math.min(...b.map((m) => m.tpsMin)), mspt: avg("mspt"), msptMax: Math.max(...b.map((m) => m.msptMax)), heapAvg: avg("heapAvg"),
      heapMin: Math.min(...b.map((m) => m.heapMin)), players: Math.max(...b.map((m) => m.players)), entities: avg("entities"), chunks: avg("chunks") });
  }
  return { points: out, size };
}

export async function renderHistory($app, days, alive) {
  const later = [], chart = (x, series, opt) => { const id = "h" + later.length; later.push(() => line(document.getElementById(id), x, series, { ...opt, group: "history", legend: true })); return `<div id="${id}"></div>`; };
  // trends need two weeks even when the charts show one day
  const [minutesText, eventsText, live] = await Promise.all([apiText("history/minutes?days=" + Math.max(14, days)), apiText("history/events"), api("live?after=999999999999")]);
  if (!alive()) return;
  const all = parseMinutes(minutesText), events = parseEvents(eventsText), now = Date.now(), from = now - days * DAY;
  const tabs = `<nav class="toc">${RANGES.map(([d, label]) => `<a href="#/history/${d}"${+d === days ? ' aria-current="page"' : ""}>${label}</a>`).join("")}</nav>`;
  const head = `<div class="report-head"><div><div class="muted small">Histórico</div><div class="rtitle">${RANGES.find(([d]) => +d === days)[1]}</div></div></div>${tabs}`;
  const off = live.history ? "" : `<div class="finding info" style="margin-top:14px"><span class="dot" aria-hidden="true">i</span><div><div class="ftitle">O histórico está desligado</div><div class="muted">Ligue <code>profiler.history.enabled: true</code> no dream.yml e rode <code>/dream template reload</code>. Ele guarda um resumo por minuto.</div></div></div>`;
  const shown = all.filter((m) => m.t >= from);
  if (!shown.length) {
    $app.innerHTML = head + off + `<div class="card empty" style="margin-top:14px"><p><b>Nada gravado neste período.</b></p>${live.history ? "<p>O primeiro ponto aparece cerca de um minuto depois de o servidor ligar.</p>" : ""}</div>`;
    return;
  }
  const start = Math.max(from, shown[0].t);
  const { points, size } = buckets(shown, start, now);
  const x = points.map((p) => p.t / 1000), col = (k) => points.map((p) => p[k]);
  const xfmt = (s) => new Date(s * 1000).toLocaleString("pt-BR", days === 1 ? { hour: "2-digit", minute: "2-digit" } : { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" });
  const visible = events.filter((e) => e.t >= start);
  const color = { crash: "--danger", lag: "--danger", plugins: "--remote", settings: "--remote", version: "--remote", java: "--remote" };
  const marks = visible.filter((e) => e.kind !== "off" && e.kind !== "stop").map((e) => ({ x: e.t / 1000, label: describeEvent(e).slice(0, 110), color: css(color[e.kind] || "--muted"), href: e.kind === "lag" ? `#/r/${e.report}` : "" }));
  const opt = { xfmt, marks };
  const weight = shown.reduce((a, m) => a + m.seconds, 0) || 1;
  const avg = (k) => shown.reduce((a, m) => a + m[k] * m.seconds, 0) / weight;
  const lagMinutes = shown.filter(isLag).length;
  const worst = shown.reduce((a, m) => (m.msptMax > a.msptMax ? m : a));
  const found = trends(all, events, now);
  const icon = { bad: "!", warn: "!", info: "i", good: "✓" };
  const every = size === 60000 ? "um ponto por minuto" : `um ponto a cada ${fmt(size / 60000, 0)} min`;

  // hour of the day x weekday-independent: share of minutes with lag
  const hours = Array.from({ length: 24 }, () => [0, 0]);
  for (const m of shown) { const h = hours[new Date(m.t).getHours()]; h[0]++; if (isLag(m)) h[1]++; }
  const top = Math.max(0.0001, ...hours.map(([n, l]) => (n ? l / n : 0)));
  const byHour = lagMinutes ? `<div id="h-hours"></div><p class="muted small">Parte dos minutos com lag em cada hora do dia, no horário deste computador. Maior barra: ${pct(top)}.</p>` : "<p class='muted none'>Nenhum minuto com lag neste período.</p>";

  $app.innerHTML = head + off + `
    <section class="block"><h1>Tendências</h1>${found.length ? `<div class="findings">${found.map((f) => `<div class="finding ${f.level}"><span class="dot" aria-hidden="true">${icon[f.level]}</span><div>
      <div class="ftitle">${esc(f.title)}</div><div class="muted">${esc(f.evidence)}</div>${f.fix ? `<div class="fix">${esc(f.fix)}</div>` : ""}</div></div>`).join("")}</div>`
    : `<div class="card"><p class="muted" style="margin:0">Nada fora do normal até agora. Algumas análises precisam de tempo: memória, 7 horas sem reiniciar; horário fixo, 3 dias; comparação semanal, duas semanas.</p></div>`}</section>
    <section class="block"><h1>Resumo</h1><div class="grid g4">
      ${stat("TPS médio", fmt(avg("tps"), 2), "ideal: 20", level(20 - avg("tps"), 0.3, 2))}
      ${stat("MSPT médio", fmt(avg("mspt"), 1) + " ms", "limite de um tick: 50 ms", level(avg("mspt"), 30, 50))}
      ${stat("Minutos com lag", fmt(lagMinutes, 0), `${pct(lagMinutes / shown.length)} do tempo · TPS abaixo de 18 ou 20+ ticks lentos`, level(lagMinutes / shown.length, 0.005, 0.05))}
      ${stat("Pior tick", fmt(worst.msptMax, 0) + " ms", xfmt(worst.t / 1000), level(worst.msptMax, 200, 1000))}
    </div></section>
    <section class="block"><h1>Ao longo do tempo</h1><div class="grid g2">
      ${card("MSPT", chart(x, [{ name: "média", values: col("mspt"), color: css("--local-ink") }], { ...opt, unit: " ms", threshold: 50 }), every)}
      ${card("TPS", chart(x, [{ name: "pior segundo", values: col("tpsMin"), color: css("--muted") }, { name: "média", values: col("tps"), color: css("--remote") }], { ...opt, min: 0, max: 21, threshold: 20, low: true }), every)}
      ${card("Memória (heap)", chart(x, [{ name: "média em uso", values: col("heapAvg"), color: css("--c1") }, { name: "mínimo (depois do GC)", values: col("heapMin"), color: css("--c3") }], { ...opt, format: (v) => fmt(v, 0) + " MB" }), "o mínimo subindo sempre indica vazamento")}
      ${card("Jogadores", chart(x, [{ name: "jogadores", values: col("players"), color: css("--c4") }], opt))}
      ${card("Entidades e chunks", chart(x, [{ name: "entidades", values: col("entities"), color: css("--c2") }, { name: "chunks", values: col("chunks"), color: css("--c4") }], opt))}
      ${card("Lag por hora do dia", byHour)}
    </div><p class="muted small">Linhas verticais: reinícios (cinza), mudanças de plugin ou configuração (azul), lags e quedas (vermelho). Clique num lag para abrir o relatório.</p></section>
    <section class="block"><h1>O que aconteceu</h1>${card("Eventos", visible.length ? `<div class="scroll"><table><tr><th>Quando</th><th>Evento</th></tr>${[...visible].reverse().slice(0, 300).map((e) =>
      `<tr><td style="white-space:nowrap">${new Date(e.t).toLocaleString("pt-BR")}</td><td class="name">${e.kind === "lag" ? `<a href="#/r/${esc(e.report)}">${esc(describeEvent(e))}</a>` : e.kind === "crash" ? `<span class="pill bad">queda</span> ${esc(describeEvent(e))}` : esc(describeEvent(e))}</td></tr>`).join("")}</table></div>` : "<p class='muted'>Nenhum evento neste período.</p>", `${visible.length} eventos`)}</section>`;
  later.forEach((f) => f());
  if (lagMinutes) columns(document.getElementById("h-hours"), hours.map(([n, l], h) => ({ label: h % 3 ? "" : h + "h", name: h + "h", value: n ? l / n : 0, tip: n ? `${l} de ${n} minutos` : "sem dados", color: css("--c2") })), { format: pct });
}
