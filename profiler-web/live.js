// Live page: polls /api/live once per second and redraws in place.
import { esc, fmt, pct, bytes, dur, css, level, card, stat, isAuto, idDate } from "./util.js";
import { drawLine } from "./charts.js";
import { api, post } from "./net.js";

const WINDOW = 300; // seconds shown

export function mountLive($app) {
  let seq = 0, rows = [], columns = [], loop = null, loopMoved = Date.now(), timer = 0, stopped = false, reportsAt = 0, info = null;
  const chartCard = (id, title) => card(title, `<svg class="chart" id="${id}" preserveAspectRatio="none"></svg><div class="legend" id="${id}-legend"></div>`, "últimos 5 min");
  $app.innerHTML = `
    <div class="report-head"><div><div class="muted small">Ao vivo</div><div class="rtitle" id="live-title">Conectando…</div></div><div id="live-controls"></div></div>
    <p class="muted small" id="live-message" role="status"></p>
    <section class="block"><div class="grid g4" id="live-stats"></div></section>
    <section class="block"><div class="grid g2">${chartCard("l-mspt", "Tempo por tick (MSPT)")}${chartCard("l-tps", "TPS")}${chartCard("l-heap", "Memória (heap)")}${chartCard("l-world", "Mundo")}</div></section>
    <section class="block"><div class="grid g2">${card("Últimos lags gravados", `<div id="live-lags" class="muted">Carregando…</div>`, "caixa-preta")}${card("Gravação", `<div id="live-recording"></div>`)}</div></section>`;
  const el = (id) => document.getElementById(id);
  const message = (text) => { if (!stopped) el("live-message").textContent = text; };

  const draw = (id, x, series, opt) => {
    el(id + "-legend").innerHTML = series.map((s) => `<span style="--c:${s.color}">${esc(s.name)}</span>`).join("");
    drawLine(el(id), x, series, { ...opt, group: "live", xfmt: (s) => (s >= -0.5 ? "agora" : `há ${dur(-s * 1000)}`) });
  };
  const column = (name) => { const i = columns.indexOf(name); return rows.map((r) => r[i]); };

  async function command(action, button) {
    button.disabled = true;
    try {
      const r = await post("control/" + action);
      message(action === "start" ? "Gravação iniciada." : action === "memory" ? "Análise de memória iniciada: o servidor para por um instante agora e de novo em 3 minutos, quando o relatório fica pronto." : "Gravação parada. O relatório aparece na lista em alguns segundos.");
      if (r.id) el("live-message").insertAdjacentHTML("beforeend", ` <a href="#/r/${esc(r.id)}">Abrir relatório ›</a>`);
      reportsAt = 0;
    } catch (e) { message(e.message); }
    button.disabled = false;
  }

  function paintControls(d) {
    const running = d.running;
    const state = `${d.controls}|${!!running}|${!!d.memory}`;
    const box = el("live-controls");
    if (box.dataset.state !== state) {
      box.dataset.state = state;
      box.innerHTML = d.controls ? `<button class="btn" data-a="memory" type="button" ${running || d.memory ? "disabled" : ""} title="Conta os objetos agora e daqui a 3 minutos. O servidor para por um instante nas duas vezes.">Analisar memória</button> <button class="btn ${running ? "" : "primary"}" data-a="${running ? "stop" : "start"}" type="button" ${d.memory ? "disabled" : ""}>${running ? "Parar e gerar relatório" : "Iniciar gravação"}</button>` : "";
      box.querySelectorAll("button").forEach((b) => b.addEventListener("click", (e) => command(b.dataset.a, e.currentTarget)));
    }
    const b = d.blackBox;
    el("live-recording").innerHTML = `<table class="kv">
      <tr><td class="muted">Gravação manual</td><td>${running ? `<span class="pill good">gravando</span> por ${esc(running.startedBy)} · ${dur(running.elapsedSeconds * 1000)} de ${dur(running.maxSeconds * 1000)}` : "parada"}</td></tr>
      ${d.memory ? `<tr><td class="muted">Memória</td><td><span class="pill good">analisando</span> ${dur(d.memory.elapsedSeconds * 1000)} de ${dur(d.memory.totalSeconds * 1000)}</td></tr>` : ""}
      <tr><td class="muted">Caixa-preta</td><td>${!b ? "desligada (<code>profiler.black-box.enabled</code>)" : b.recordingLag ? `<span class="pill warn">gravando um lag</span>` : `<span class="pill good">vigiando</span>${b.cooldownSeconds ? ` · próximo relatório em ${dur(b.cooldownSeconds * 1000)}` : ""}`}</td></tr>
      <tr><td class="muted">Histórico</td><td>${d.history ? `<span class="pill good">ligado</span> · <a href="#/history/1">ver</a>` : "desligado (<code>profiler.history.enabled</code>)"}</td></tr></table>
      ${d.controls ? "" : `<p class="muted small">Para iniciar e parar daqui, ligue <code>profiler.web.controls</code> no dream.yml. Pelo jogo: <code>/dream profiler start</code>.</p>`}`;
  }

  function paint(d) {
    if (loop !== d.loop) { loop = d.loop; loopMoved = Date.now(); }
    const silent = d.sinceTickMs ?? 0;
    // the tick loop keeps counting while the server is paused without players; frozen, it stands still
    const frozen = silent > 3000 && Date.now() - loopMoved > 3000, paused = silent > 3000 && !frozen;
    const r = rows[rows.length - 1], v = (n) => r[columns.indexOf(n)];
    el("live-title").innerHTML = frozen ? `<span class="pill bad">sem resposta</span> Um tick está demorando há ${dur(silent)}`
      : paused ? `<span class="pill">pausado</span> Sem jogadores, o servidor parou de rodar ticks`
      : r ? `<span class="pill ${level(20 - v("tps"), 0.5, 3)}">${v("tps") >= 19.5 ? "saudável" : v("tps") >= 17 ? "oscilando" : "com lag"}</span> ${fmt(v("tps"), 1)} TPS` : "Esperando os primeiros dados…";
    paintControls(d);
    if (!r) return;
    el("live-stats").innerHTML = [
      stat("TPS", fmt(v("tps"), 1), "ideal: 20", level(20 - v("tps"), 0.5, 3)),
      stat("MSPT", fmt(v("msptAvg"), 1) + " ms", `pior tick do segundo: ${fmt(v("msptMax"), 0)} ms`, level(v("msptAvg"), 30, 50)),
      stat("Heap", bytes(v("heapUsed")), `máximo: ${bytes(d.maxHeap)}`, level(v("heapUsed") / d.maxHeap, 0.8, 0.95)),
      stat("CPU do servidor", v("cpuProcess") >= 0 ? pct(v("cpuProcess")) : "–", v("cpuMachine") >= 0 ? `máquina: ${pct(v("cpuMachine"))}` : "de todos os núcleos"),
      stat("Jogadores", fmt(v("players"), 0)), stat("Entidades", fmt(v("entities"), 0)), stat("Chunks carregados", fmt(v("chunks"), 0)),
    ].join("");
    const now = r[0], x = rows.map((row) => (row[0] - now) / 1000);
    // one huge tick would flatten five minutes of chart: the scale follows the usual ticks, the line is cut at the top
    const worst = column("msptMax"), sorted = [...worst].sort((a, b) => a - b), peak = sorted[sorted.length - 1];
    const top = Math.min(peak * 1.08, Math.max(60, sorted[Math.floor((sorted.length - 1) * 0.9)] * 1.5));
    draw("l-mspt", x, [{ name: peak > top ? `pior tick (pico de ${fmt(peak, 0)} ms, acima da escala)` : "pior tick", values: worst, color: css("--c2") }, { name: "média", values: column("msptAvg"), color: css("--local-ink") }], { unit: " ms", threshold: 50, max: Math.max(55, top) });
    draw("l-tps", x, [{ name: "TPS", values: column("tps"), color: css("--remote") }], { min: 0, max: 21, threshold: 20, low: true });
    draw("l-heap", x, [{ name: "reservado", values: column("heapCommitted"), color: css("--muted") }, { name: "em uso", values: column("heapUsed"), color: css("--c1") }], { format: bytes });
    draw("l-world", x, [{ name: "entidades", values: column("entities"), color: css("--c2") }, { name: "chunks", values: column("chunks"), color: css("--c4") }], {});
  }

  async function lags() {
    if (Date.now() - reportsAt < 10000) return;
    reportsAt = Date.now();
    const list = (await api("reports")).reports.filter((r) => isAuto(r.id)).slice(0, 8);
    if (stopped) return;
    el("live-lags").innerHTML = list.length ? `<div class="list">${list.map((r) => `<div class="report"><a href="#/r/${esc(r.id)}"><b>${idDate(r.id).toLocaleString("pt-BR")}</b></a><span class="muted">${bytes(r.size)}</span></div>`).join("")}</div>` : "Nenhum lag gravado ainda.";
  }

  async function tick() {
    if (stopped) return;
    if (!document.hidden) {
      try {
        const d = await api("live?after=" + seq);
        if (stopped) return;
        if (d.seq < seq) { seq = 0; rows = []; } // the server restarted: its counter began again
        else {
          columns = d.columns;
          rows = rows.concat(d.rows).slice(-WINDOW);
          seq = d.seq;
          info = d;
          paint(d);
        }
        if (el("live-message").dataset.offline) { delete el("live-message").dataset.offline; message(""); }
        await lags();
      } catch (e) {
        if (stopped) return;
        el("live-message").dataset.offline = "1";
        message(e instanceof TypeError ? "Sem conexão com o servidor. Tentando de novo…" : e.message);
        if (e instanceof TypeError) el("live-title").innerHTML = `<span class="pill bad">fora do ar</span> O servidor não responde`;
      }
    }
    if (!stopped) timer = setTimeout(tick, 1000);
  }
  tick();
  return { stop() { stopped = true; clearTimeout(timer); }, redraw() { if (info) paint(info); } };
}
