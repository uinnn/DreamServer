// Dream Profiler viewer. No dependencies: the server serves these files from its jar.
import { mountFlame, timeByOwner, childrenOf, dominantPath, LIBRARIES, ownerResolver } from "./flame.js";
import { diagnose } from "./diagnose.js";
import { renderTimings, bindTimings, hasTimings } from "./timings.js";
import { mountLive } from "./live.js";
import { renderHistory } from "./history.js";

const $app = document.getElementById("app");
const $crumbs = document.getElementById("crumbs");
const $tip = document.getElementById("tip");

// ---------------------------------------------------------------- theme
document.getElementById("theme").addEventListener("click", () => {
  const next = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
  document.documentElement.dataset.theme = next;
  localStorage.setItem("dp-theme", next);
  lastView = "";
  route(); // charts and the flame graph read colors from CSS
});

// ---------------------------------------------------------------- token, api, routing
const cache = new Map();
function readToken() {
  const m = location.hash.match(/[?&]t=([0-9a-f]+)/);
  if (m) {
    if (sessionStorage.getItem("dp-token") !== m[1]) cache.clear();
    sessionStorage.setItem("dp-token", m[1]);
    history.replaceState(null, "", location.pathname + location.hash.replace(/[?&]t=[0-9a-f]+/, ""));
  }
  return sessionStorage.getItem("dp-token") || "";
}
readToken();

async function request(path, method = "GET") {
  const res = await fetch("api/" + path, { method, headers: { "X-Dream-Token": readToken() } });
  if (res.status === 401) throw new Error("Token inválido ou ausente. Abra o link gerado por /dream profiler open.");
  if (!res.ok) {
    const reason = { 403: "Os botões estão desligados: ligue profiler.web.controls no dream.yml.", 409: "Nada a fazer: a gravação já estava nesse estado.", 503: "O servidor está ocupado; o pedido roda quando o tick atual acabar." };
    throw new Error((method === "POST" && reason[res.status]) || "Erro " + res.status + " ao carregar " + path);
  }
  return res;
}
const api = async (path) => (await request(path)).json();
const apiText = async (path) => (await request(path)).text();
const post = async (path) => (await request(path, "POST")).json();

async function report(id) {
  if (!cache.has(id)) cache.set(id, api("reports/" + id));
  return cache.get(id);
}

let lastView = "";
let livePage = null;
let visit = 0; // changes on every navigation: a slow answer must not paint over the page opened after it
window.addEventListener("hashchange", () => { readToken(); route(); });

async function route() {
  const hash = location.hash.replace(/^#/, "").replace(/\?.*$/, "");
  const parts = hash.split("/").filter(Boolean);
  const mine = ++visit;
  const page = parts[0] === "live" ? "live" : parts[0] === "history" ? "history" : "reports";
  document.querySelectorAll("#main-nav a").forEach((a) => (a.dataset.page === page ? a.setAttribute("aria-current", "page") : a.removeAttribute("aria-current")));
  if (page === "live" && livePage) { livePage.redraw(); return; }
  if (livePage) { livePage.stop(); livePage = null; }
  $tip.hidden = true;
  try {
    if (page === "live") {
      lastView = "live";
      $crumbs.textContent = "";
      livePage = mountLive($app, ui);
      return;
    }
    if (page === "history") {
      const days = [1, 7, 30].includes(+parts[1]) ? +parts[1] : 1;
      $crumbs.textContent = "";
      if (lastView !== "history") $app.innerHTML = `<p class="muted pad">Carregando histórico…</p>`;
      lastView = "history";
      await renderHistory($app, days, ui, () => mine === visit);
      return;
    }
    if (parts[0] === "r" && /^\d{8}-\d{6}(-auto)?$/.test(parts[1] || "")) {
      const id = parts[1];
      const view = parts[2] === "spike" ? "spike:" + id + ":" + parts[3] : "report:" + id;
      $crumbs.innerHTML = `<a href="#/">Relatórios</a> / <a href="#/r/${id}">${id}</a>${parts[2] === "spike" ? ` / pico do tick #${esc(parts[3])}` : ""}`;
      if (view !== lastView) $app.innerHTML = `<p class="muted pad">Carregando relatório ${id}…</p>`;
      const r = await report(id);
      if (mine !== visit) return;
      if (parts[2] === "spike") renderSpike(r, +parts[3]);
      else if (view !== lastView || !document.getElementById("summary")) renderReport(r);
      lastView = view;
      if (parts[2] && parts[2] !== "spike") document.getElementById(parts[2])?.scrollIntoView({ behavior: "smooth", block: "start" });
      else if (parts[2] === "spike") scrollTo(0, 0);
    } else if (parts[0] === "c" && parts[1] && parts[2]) {
      lastView = "compare";
      $crumbs.innerHTML = `<a href="#/">Relatórios</a> / comparar`;
      $app.innerHTML = `<p class="muted pad">Carregando os dois relatórios…</p>`;
      const [a, b] = await Promise.all([report(parts[1]), report(parts[2])]);
      if (mine === visit) renderCompare(a, b);
    } else {
      lastView = "list";
      $crumbs.textContent = "";
      const data = await api("reports");
      if (mine === visit) renderList(data);
    }
  } catch (e) {
    if (mine === visit) $app.innerHTML = `<div class="card error">${esc(e.message)}</div>`;
  }
}

// ---------------------------------------------------------------- helpers
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
const fmt = (n, d = 1) => (n == null || isNaN(n) ? "–" : Number(n).toLocaleString("pt-BR", { maximumFractionDigits: d, minimumFractionDigits: 0 }));
const pct = (f, d = 1) => fmt(f * 100, d) + "%";
const avg = (a) => (a.length ? a.reduce((x, y) => x + y, 0) / a.length : 0);
const known = (a) => a.some((v) => v >= 0);
function bytes(b) {
  if (b == null) return "–";
  const u = ["B", "KB", "MB", "GB", "TB"];
  let i = 0;
  while (Math.abs(b) >= 1024 && i < u.length - 1) { b /= 1024; i++; }
  return fmt(b, i < 2 ? 0 : 1) + " " + u[i];
}
function dur(ms) {
  const s = Math.round(ms / 1000);
  if (s < 60) return (ms < 10000 ? fmt(ms / 1000, 1) : s) + " s";
  const m = Math.floor(s / 60);
  return m < 60 ? `${m} min ${s % 60} s` : `${Math.floor(m / 60)} h ${m % 60} min`;
}
const css = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
const level = (v, good, warn) => (v <= good ? "good" : v <= warn ? "warn" : "bad");
function idDate(id) {
  const [d, t] = id.split("-");
  return new Date(+d.slice(0, 4), +d.slice(4, 6) - 1, +d.slice(6, 8), +t.slice(0, 2), +t.slice(2, 4), +t.slice(4, 6));
}
const isAuto = (id) => id.endsWith("-auto");
/** Why the black box wrote this report, with a link to the tick that started it. */
function triggerHtml(r) {
  const tr = r.meta.trigger;
  if (!tr) return "";
  const spike = r.ticks.spikes.reduce((best, s) => (Math.abs(s[1] - tr.offsetMs) <= 5 && (!best || s[2] > best[2]) ? s : best), null);
  const title = tr.kind === "spike"
    ? `A caixa-preta gravou este lag: um tick levou ${fmt(tr.value, 0)} ms`
    : tr.kind === "freeze"
    ? `A caixa-preta gravou este lag: o servidor estava congelado havia ${fmt(tr.value / 1000, 0)} s`
    : `A caixa-preta gravou este lag: o TPS ficou em ${fmt(tr.value, 1)}`;
  const limit = tr.kind !== "low-tps" ? `${fmt(tr.limit, 0)} ms` : `abaixo de ${fmt(tr.limit, 1)} TPS`;
  return `<div class="finding warn" style="margin-top:14px"><span class="dot" aria-hidden="true">!</span><div>
    <div class="ftitle">${title}</div>
    <div class="muted">Aconteceu ${dur(tr.offsetMs)} depois do começo do relatório (limite configurado: ${limit}). ${r.timings
      ? "O lag continuou, então o tempo exato de entidades, chunks e plugins foi medido a partir dali."
      : (tr.kind === "freeze" ? "O relatório foi gravado com o servidor ainda preso" : "O lag não continuou depois disso") + ", então não há tempo exato por entidade, chunk ou plugin."} A caixa-preta não mede alocação de memória.</div>
    ${spike ? `<a class="more" href="#/r/${r.id}/spike/${spike[0]}">Ver o que o servidor fazia nesse tick ›</a>` : ""}</div></div>`;
}
const card = (title, body, extra = "", id = "") =>
  `<div class="card"${id ? ` id="${id}"` : ""}><h2>${title}${extra ? `<small>${extra}</small>` : ""}</h2>${body}</div>`;
const stat = (label, value, hint = "", cls = "") =>
  `<div class="card stat ${cls}"><div class="label">${label}</div><div class="value">${value}</div>${hint ? `<div class="hint">${hint}</div>` : ""}</div>`;
function splitFrame(f) {
  const i = f.lastIndexOf(".", f.lastIndexOf(".") - 1);
  return i < 0 ? ["", f] : [f.slice(0, i + 1), f.slice(i + 1)];
}
function column(r, name) {
  const i = r.seconds.columns.indexOf(name);
  return r.seconds.rows.map((row) => row[i]);
}
const sectionHead = (id, title, extra = "") =>
  `<h1><a class="anchor" href="#/r/${currentId}/${id}" title="Link para esta seção">#</a>${title}${extra}</h1>`;
let currentId = "";

// ---------------------------------------------------------------- report list
function renderList(data) {
  const live = data.running
    ? `<div class="card" style="margin-bottom:14px"><h2><span class="pill good">gravando</span> Sessão em andamento</h2>
       <p class="muted">Iniciada por ${esc(data.running.startedBy)} · ${dur(data.running.elapsedSeconds * 1000)} de ${dur(data.running.maxSeconds * 1000)} ·
       ${fmt(data.running.ticks, 0)} ticks · ${fmt(data.running.samples, 0)} amostras. Use <code>/dream profiler stop</code> para gerar o relatório.</p></div>`
    : "";
  if (!data.reports.length) {
    $app.innerHTML = live + `<div class="card empty"><p><b>Nenhum relatório ainda.</b></p>
      <p>No jogo ou no console: <code>/dream profiler start</code>, espere o lag acontecer e depois <code>/dream profiler stop</code>.</p></div>`;
    return;
  }
  $app.innerHTML = live + card("Relatórios", `<div class="list">${data.reports.map((r) =>
    `<label class="report"><input type="checkbox" value="${r.id}" aria-label="Selecionar para comparar">
      <a href="#/r/${r.id}"><b>${idDate(r.id).toLocaleString("pt-BR")}</b> <span class="muted mono">${r.id}</span>${isAuto(r.id) ? ` <span class="pill warn">caixa-preta</span>` : ""}</a>
      <span class="muted">${bytes(r.size)}</span></label>`).join("")}</div>
    <div class="row-actions"><button class="btn primary" id="compare" type="button" disabled>Comparar 2 selecionados</button>
    <span class="muted">Marque o relatório de antes e o de depois.</span></div>`, `${data.reports.length} salvos`);
  const boxes = [...$app.querySelectorAll("input[type=checkbox]")];
  const button = document.getElementById("compare");
  const picked = [];
  boxes.forEach((box) => box.addEventListener("change", () => {
    if (box.checked) { picked.push(box.value); if (picked.length > 2) boxes.find((b) => b.value === picked.shift()).checked = false; }
    else picked.splice(picked.indexOf(box.value), 1);
    button.disabled = picked.length !== 2;
  }));
  button.addEventListener("click", () => {
    const [a, b] = [...picked].sort(); // older first
    location.hash = `#/c/${a}/${b}`;
  });
}

// ---------------------------------------------------------------- report
function summaryCards(r) {
  const t = r.ticks, p = t.percentiles, meta = r.meta, sys = r.system;
  const tps = column(r, "tps"), heap = column(r, "heapUsed"), cpu = column(r, "cpuProcess");
  const gcPause = r.gc.reduce((a, g) => a + g.pauseMs, 0);
  return `<div class="grid g4" id="summary">
    ${stat("Duração", dur(meta.durationMs), `${fmt(t.count, 0)} ticks · ${r.seconds.rows.length} s de série`)}
    ${stat("TPS médio", fmt(avg(tps), 2), "ideal: 20", level(20 - avg(tps), 0.3, 2))}
    ${stat("MSPT médio", fmt(t.avg / 1000, 2) + " ms", "limite de um tick: 50 ms", level(t.avg / 1000, 30, 50))}
    ${stat("MSPT p95 / p99", `${fmt(p.p95 / 1000, 1)} / ${fmt(p.p99 / 1000, 1)}`, "ms; 95% e 99% dos ticks abaixo disso", level(p.p99 / 1000, 40, 50))}
    ${stat("Pior tick", fmt(p.max / 1000, 0) + " ms", `${t.spikes.length} ticks acima de 50 ms`, level(p.max / 1000, 50, 200))}
    ${stat("Pausas do GC", fmt(gcPause, 0) + " ms", `${r.gc.length} coletas · ${pct(gcPause / Math.max(1, meta.durationMs), 2)} do tempo`, level(gcPause / Math.max(1, meta.durationMs), 0.01, 0.05))}
    ${stat("Heap (pico)", bytes(Math.max(0, ...heap)), `máximo: ${bytes(sys.maxHeap)}`, level(Math.max(0, ...heap) / sys.maxHeap, 0.7, 0.9))}
    ${stat("CPU do servidor", known(cpu) ? pct(avg(cpu.filter((v) => v >= 0))) : "–", `${sys.cores} núcleos · máquina ${known(column(r, "cpuMachine")) ? pct(avg(column(r, "cpuMachine").filter((v) => v >= 0))) : "indisponível neste sistema"}`)}
  </div>`;
}

function diagnosticsHtml(r) {
  const findings = diagnose(r);
  const icon = { bad: "!", warn: "!", info: "i", good: "✓" };
  const counts = { bad: 0, warn: 0, info: 0, good: 0 };
  findings.forEach((f) => counts[f.level]++);
  return `<div class="findings">${findings.map((f) => `
    <div class="finding ${f.level}">
      <span class="dot" aria-hidden="true">${icon[f.level]}</span>
      <div><div class="ftitle">${esc(f.title)}</div>
        <div class="muted">${esc(f.evidence)}</div>
        ${f.fix ? `<div class="fix">${f.fix}</div>` : ""}
        ${f.link ? `<a class="more" href="#/r/${currentId}/${f.link}">Ver detalhes ›</a>` : ""}</div>
    </div>`).join("")}</div>`;
  // f.fix is built by diagnose.js from fixed strings (no report data), so it may carry <code> markup
}

function renderReport(r) {
  currentId = r.id;
  const t = r.ticks, meta = r.meta, sys = r.system;
  const x = column(r, "t");
  const server = r.threads.find((th) => th.name === "Server thread");
  const totalSamples = r.threads.reduce((a, th) => a + th.samples, 0);

  const charts = `<div class="grid g2">
    ${card("Tempo por tick (MSPT)", chart(x, [
      { name: "máximo no segundo", values: column(r, "msptMax"), color: css("--c2") },
      { name: "média no segundo", values: column(r, "msptAvg"), color: css("--local-ink") },
    ], { unit: " ms", threshold: 50, marks: t.spikes.slice(0, 400).map((s) => ({ x: s[1] / 1000, label: `pico de ${fmt(s[2] / 1000, 0)} ms`, color: css("--danger"), href: `#/r/${r.id}/spike/${s[0]}` })) }), "por segundo · clique num pico")}
    ${card("TPS", chart(x, [{ name: "TPS", values: column(r, "tps"), color: css("--remote") }], { unit: "", min: 0, max: 21, threshold: 20 }))}
    ${card("Memória (heap)", chart(x, [
      { name: "reservado", values: column(r, "heapCommitted"), color: css("--muted") },
      { name: "em uso", values: column(r, "heapUsed"), color: css("--c1") },
    ], { format: bytes, marks: r.gc.map((g) => ({ x: g.t / 1000, label: `${g.name}: ${fmt(g.pauseMs, 1)} ms (${g.cause})` })) }), "linhas: coletas do GC")}
    ${card("CPU", chart(x, [
      ...(known(column(r, "cpuMachine")) ? [{ name: "máquina", values: column(r, "cpuMachine").map((v) => Math.max(0, v) * 100), color: css("--muted") }] : []),
      { name: "servidor", values: column(r, "cpuProcess").map((v) => Math.max(0, v) * 100), color: css("--c3") },
    ], { unit: "%", min: 0, max: 100 }))}
    ${card("Mundo", chart(x, [
      { name: "entidades", values: column(r, "entities"), color: css("--c2") },
      { name: "chunks carregados", values: column(r, "chunks"), color: css("--c4") },
    ], {}), `${fmt(Math.max(0, ...column(r, "players")), 0)} jogadores no pico`)}
    ${card("Distribuição dos ticks", histogram(t.micros), "quantos ticks em cada faixa de tempo")}
  </div>`;

  const owners = server ? timeByOwner(r, server) : [];
  const ownersHtml = owners.length
    ? `<div class="scroll"><table><tr><th>Quem</th><th class="num">Tempo</th><th>Parte da thread principal</th></tr>${owners.slice(0, 40).map((o) =>
      `<tr><td>${esc(o.name)} ${o.plugin ? `<span class="pill warn">plugin</span>` : ""}</td><td class="num">${fmt(o.samples * meta.intervalMs / 1000, 1)} s</td>
       <td><div class="bar"><i style="width:${(o.samples / server.samples) * 100}%${o.plugin ? ";background:var(--c2)" : ""}"></i></div> <span class="muted">${pct(o.samples / server.samples)}</span></td></tr>`).join("")}</table></div>
       <p class="muted small">O tempo vai para o plugin mais fundo na pilha (quem pediu o trabalho); sem plugin, para o dono do método.</p>`
    : "<p class='muted'>Sem amostras da thread principal.</p>";

  const threads = `<table><tr><th>Thread</th><th class="num">Amostras</th><th>Parte do total</th></tr>${r.threads.slice(0, 25).map((th) =>
    `<tr><td class="name">${esc(th.name)}</td><td class="num">${fmt(th.samples, 0)}</td>
     <td><div class="bar"><i style="width:${(th.samples / Math.max(1, totalSamples)) * 100}%"></i></div></td></tr>`).join("")}</table>`;

  const allocTotal = r.allocations.byClass.reduce((a, c) => a + c[1], 0);
  const allocs = `<div class="scroll"><table><tr><th>Classe</th><th class="num">Alocado</th><th>%</th></tr>${r.allocations.byClass.slice(0, 60).map(([c, b]) =>
    `<tr><td class="name mono">${esc(c)}</td><td class="num">${bytes(b)}</td><td><div class="bar"><i style="width:${(b / Math.max(1, allocTotal)) * 100}%"></i></div></td></tr>`).join("")}</table></div>`;
  const locks = r.locks.length
    ? `<table><tr><th>Monitor</th><th class="num">Esperas</th><th class="num">Total</th><th class="num">Maior</th></tr>${r.locks.slice(0, 30).map(([c, n, total, max]) =>
      `<tr><td class="name mono">${esc(c)}</td><td class="num">${fmt(n, 0)}</td><td class="num">${fmt(total, 1)} ms</td><td class="num">${fmt(max, 1)} ms</td></tr>`).join("")}</table>`
    : `<p class='muted'>Nenhuma thread esperou mais de ${r.meta.trigger ? 20 : 5} ms por uma trava.</p>`;
  const traced = new Set((r.spikeTraces || []).map((s) => s.tick));
  const spikes = t.spikes.length
    ? `<div class="scroll"><table><tr><th>Quando</th><th class="num">Tick</th><th class="num">Duração</th><th></th></tr>${t.spikes.slice().sort((a, b) => b[2] - a[2]).slice(0, 200).map(([i, ms, us]) =>
      `<tr class="link" data-href="#/r/${r.id}/spike/${i}"><td>${dur(ms)} após o início</td><td class="num">#${fmt(i, 0)}</td>
       <td class="num"><span class="pill ${level(us / 1000, 50, 200)}">${fmt(us / 1000, 0)} ms</span></td>
       <td class="muted">${traced.has(i) ? "amostras ›" : "contexto ›"}</td></tr>`).join("")}</table></div>`
    : "<p class='muted'>Nenhum tick passou de 50 ms.</p>";
  const gcs = r.gc.length
    ? `<div class="scroll"><table><tr><th>Quando</th><th>Coletor</th><th>Causa</th><th class="num">Pausa</th><th class="num">Maior pausa</th></tr>${r.gc.map((g) =>
      `<tr><td>${dur(g.t)}</td><td>${esc(g.name)}</td><td class="muted">${esc(g.cause)}</td><td class="num">${fmt(g.pauseMs, 1)} ms</td><td class="num">${fmt(g.longestPauseMs, 1)} ms</td></tr>`).join("")}</table></div>`
    : "<p class='muted'>Nenhuma coleta durante a sessão.</p>";
  const plugins = `<table><tr><th>Plugin</th><th>Versão</th><th>Estado</th></tr>${r.plugins.map((pl) =>
    `<tr><td>${esc(pl.name)}</td><td class="mono">${esc(pl.version)}</td><td><span class="pill ${pl.enabled ? "good" : "bad"}">${pl.enabled ? "ativo" : "desativado"}</span></td></tr>`).join("") || "<tr><td class='muted'>Nenhum</td></tr>"}</table>`;
  const worlds = `<table><tr><th>Mundo</th><th class="num">Jogadores</th><th class="num">Entidades</th><th class="num">Block entities</th><th class="num">Chunks</th></tr>${r.worlds.map((w) =>
    `<tr><td>${esc(w.name)} <span class="muted">${esc(w.env)}</span></td><td class="num">${fmt(w.players, 0)}</td><td class="num">${fmt(w.entities, 0)}</td><td class="num">${fmt(w.tileEntities, 0)}</td><td class="num">${fmt(w.chunks, 0)}</td></tr>`).join("")}</table>`;
  const system = `<table class="kv">
    <tr><td class="muted">Servidor</td><td>${esc(meta.server)}</td></tr>
    <tr><td class="muted">Template</td><td>${esc(meta.template)}</td></tr>
    <tr><td class="muted">Java</td><td>${esc(sys.java)} · ${esc(sys.vm)} (${esc(sys.vendor)})</td></tr>
    <tr><td class="muted">Sistema</td><td>${esc(sys.os)} · ${sys.cores} núcleos · ${bytes(sys.memory)} de RAM</td></tr>
    <tr><td class="muted">Heap máximo</td><td>${bytes(sys.maxHeap)} · GC: ${esc((sys.gc || []).join(", "))}</td></tr>
    <tr><td class="muted">Distâncias</td><td>visão ${meta.viewDistance} · simulação ${meta.simulationDistance}</td></tr>
    <tr><td class="muted">Sessão</td><td>${esc(meta.startedBy)} · ${new Date(meta.start).toLocaleString("pt-BR")} · ${esc(meta.stopReason)} · amostra a cada ${meta.intervalMs} ms</td></tr>
    <tr><td class="muted">Flags da JVM</td><td class="mono">${(sys.flags || []).map(esc).join(" ") || "–"}</td></tr></table>`;

  $app.innerHTML = `
    <div class="report-head">
      <div><div class="muted small">Relatório</div><div class="rtitle">${idDate(r.id).toLocaleString("pt-BR")} · ${dur(meta.durationMs)}</div></div>
      <button class="btn" id="export" type="button">Exportar JSON</button>
    </div>
    ${triggerHtml(r)}
    <nav class="toc">${[["diagnostico", "Diagnóstico"], ["tempo", "Ao longo do tempo"], ...(hasTimings(r) ? [["stages", "Tick por dentro"], ["entities", "Entidades"], ["plugins", "Plugins"], ["chunkio", "Chunks"]] : []), ["cpu", "CPU"], ["spikes", "Picos"], ["memory", "Memória"], ["server", "Servidor"]]
      .map(([id, label]) => `<a href="#/r/${r.id}/${id}">${label}</a>`).join("")}</nav>
    <section class="block" id="diagnostico">${sectionHead("diagnostico", "Diagnóstico")}${diagnosticsHtml(r)}</section>
    <section class="block"><h1>Resumo</h1>${summaryCards(r)}</section>
    <section class="block" id="tempo">${sectionHead("tempo", "Ao longo do tempo")}${charts}</section>
    ${hasTimings(r) ? renderTimings(r) : ""}
    <section class="block" id="cpu">${sectionHead("cpu", "CPU: onde o tempo foi gasto")}
      ${card("Flame graph", `<div id="flame"></div>`, `<select id="thread" aria-label="Thread">${r.threads.map((th, i) => `<option value="${i}">${esc(th.name)} · ${fmt(th.samples, 0)}</option>`).join("")}</select>`)}
      <div class="grid g2" style="margin-top:14px">${card("Tempo por plugin e componente", ownersHtml, "thread principal")}${card("Métodos mais pesados", server ? hotMethods(r, server) : "", "tempo próprio, thread principal")}</div>
      <div class="grid g2" style="margin-top:14px">${card("Árvore de chamadas", `<div class="tree" id="tree"></div>`, "thread escolhida no flame graph")}${card("Threads", threads, fmt(totalSamples, 0) + " amostras")}</div>
    </section>
    <section class="block" id="spikes">${sectionHead("spikes", "Picos de lag")}<div class="grid g2">${card("Ticks acima de 50 ms", spikes, `${t.spikes.length} picos · clique para abrir`)}${card("Coletas de lixo (GC)", gcs, `${r.gc.length} coletas`, "gc")}</div></section>
    <section class="block" id="memory">${sectionHead("memory", "Memória e travas")}<div class="grid g2">${card("O que mais aloca memória", allocs, bytes(allocTotal) + " amostrados")}${card("Esperas por travas (locks)", locks)}</div></section>
    <section class="block" id="server">${sectionHead("server", "Servidor")}<div class="grid g2">${card("Sistema", system)}${card("Mundos", worlds)}</div>
      <div style="margin-top:14px">${card("Plugins", plugins, r.plugins.length + " plugins")}</div></section>`;

  bindCharts();
  bindRowLinks();
  if (hasTimings(r)) bindTimings(r, $tip);
  document.getElementById("export").addEventListener("click", () => download(r));
  const select = document.getElementById("thread");
  const flame = mountFlame(document.getElementById("flame"), { report: r, thread: r.threads[0], intervalMs: meta.intervalMs, tip: $tip });
  const treeEl = document.getElementById("tree");
  const sync = () => { const th = r.threads[+select.value]; flame.setThread(th); renderTree(treeEl, r, th); };
  select.addEventListener("change", sync);
  renderTree(treeEl, r, r.threads[0]);
}

function download(r) {
  const blob = new Blob([JSON.stringify(r)], { type: "application/json" });
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = `dream-profiler-${r.id}.json`;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

function bindRowLinks() {
  $app.querySelectorAll("tr[data-href]").forEach((row) => row.addEventListener("click", () => { location.hash = row.dataset.href; }));
}

function hotMethods(r, th) {
  const self = new Map();
  for (let i = 1; i < th.frame.length; i++) if (th.self[i]) self.set(th.frame[i], (self.get(th.frame[i]) || 0) + th.self[i]);
  const rows = [...self.entries()].sort((a, b) => b[1] - a[1]).slice(0, 40);
  return `<div class="scroll"><table><tr><th>Método</th><th class="num">Tempo</th><th>%</th></tr>${rows.map(([f, n]) => {
    const [pkg, name] = splitFrame(r.frames[f]);
    return `<tr><td class="name mono"><span class="muted">${esc(pkg)}</span>${esc(name)}</td><td class="num">${fmt((n * r.meta.intervalMs) / 1000, 1)} s</td>
      <td><div class="bar"><i style="width:${(n / Math.max(1, th.samples)) * 100}%"></i></div></td></tr>`;
  }).join("")}</table></div>`;
}

// call tree: rows rendered lazily on expand
function renderTree(el, r, th) {
  if (!th || !th.frame || th.frame.length < 2) { el.innerHTML = "<p class='muted'>Sem amostras.</p>"; return; }
  const kids = childrenOf(th);
  const total = Math.max(1, th.total[0]);
  el.innerHTML = "";
  const add = (parentEl, node, depth) => {
    const row = document.createElement("div");
    row.className = "row";
    const [pkg, name] = splitFrame(r.frames[th.frame[node]] ?? "");
    const share = th.total[node] / total;
    row.innerHTML = `<div class="fn" style="padding-left:${depth * 14}px" title="${esc(r.frames[th.frame[node]])}">
      <span class="tog">${kids[node].length ? "▸" : ""}</span><span class="pkg">${esc(pkg)}</span>${esc(name)}</div>
      <div class="num">${pct(share)}</div><div class="bar"><i style="width:${share * 100}%"></i></div>`;
    parentEl.appendChild(row);
    const box = document.createElement("div");
    parentEl.appendChild(box);
    let open = false;
    const toggle = () => {
      open = !open;
      row.querySelector(".tog").textContent = kids[node].length ? (open ? "▾" : "▸") : "";
      if (open && !box.childElementCount) for (const k of kids[node]) if (th.total[k] / total >= 0.001) add(box, k, depth + 1);
      box.hidden = !open;
    };
    if (kids[node].length) row.addEventListener("click", toggle);
    if (kids[node].length && share >= 0.25 && depth < 40) toggle(); // open the dominant path
  };
  for (const k of kids[0]) if (th.total[k] / total >= 0.001) add(el, k, 0);
}

// ---------------------------------------------------------------- one lag spike
function renderSpike(r, tick) {
  currentId = r.id;
  const spike = r.ticks.spikes.find((s) => s[0] === tick);
  if (!spike) { $app.innerHTML = `<div class="card error">Pico do tick #${esc(tick)} não encontrado.</div>`; return; }
  const [, offsetMs, micros] = spike;
  const trace = (r.spikeTraces || []).find((s) => s.tick === tick);
  const at = offsetMs / 1000;
  // per-second context: 10 s before, 5 s after
  const rows = r.seconds.rows.filter((row) => row[0] >= at - 10 && row[0] <= at + 5);
  const ctx = { ...r, seconds: { columns: r.seconds.columns, rows } };
  const x = rows.map((row) => row[0]);
  const near = r.gc.filter((g) => Math.abs(g.t / 1000 - at) <= 2);
  const neighbours = r.ticks.spikes.filter((s) => Math.abs(s[1] - offsetMs) <= 10000 && s[0] !== tick);
  const before = r.ticks.micros.slice(Math.max(0, tick - 40), tick + 20);
  const i = (n) => r.seconds.columns.indexOf(n);
  const row = rows.reduce((best, cur) => (Math.abs(cur[0] - at) < Math.abs((best?.[0] ?? 1e9) - at) ? cur : best), null);

  const summary = `<div class="grid g4">
    ${stat("Duração do tick", fmt(micros / 1000, 0) + " ms", `${fmt(micros / 50000, 1)}× o limite de 50 ms`, level(micros / 1000, 50, 200))}
    ${stat("Quando", dur(offsetMs), "após o início da sessão")}
    ${stat("GC por perto", near.length ? fmt(near.reduce((a, g) => a + g.pauseMs, 0), 0) + " ms" : "nenhum", near.length ? near.map((g) => esc(g.cause)).join(", ") : "±2 s do pico", near.some((g) => g.pauseMs > micros / 2000) ? "bad" : "")}
    ${stat("Outros picos", fmt(neighbours.length, 0), "nos 10 s em volta")}
    ${row ? stat("Entidades", fmt(row[i("entities")], 0), `${fmt(row[i("chunks")], 0)} chunks · ${fmt(row[i("players")], 0)} jogadores`) : ""}
    ${row ? stat("Heap", bytes(row[i("heapUsed")]), row[i("cpuProcess")] >= 0 ? `CPU do servidor ${pct(row[i("cpuProcess")])}` : "") : ""}
  </div>`;

  let cause = "";
  if (near.some((g) => g.longestPauseMs > micros / 1000 / 2)) {
    cause = `<div class="finding bad"><span class="dot">!</span><div><div class="ftitle">Provável causa: pausa do GC</div><div class="muted">Uma coleta pausou o servidor por ${fmt(Math.max(...near.map((g) => g.longestPauseMs)), 0)} ms perto deste tick.</div></div></div>`;
  } else if (trace && trace.samples) {
    const th = { ...trace, name: "pico" };
    const top = timeByOwner(r, th)[0];
    const owner = ownerResolver(r);
    // deepest frame of the dominant path that is not library code or a JVM lambda
    const path = dominantPath(r, th).filter((f) => f.name && !f.name.startsWith("0x") && !LIBRARIES.has(owner(r.frames.indexOf(f.name)).name));
    const doing = path[path.length - 1];
    if (doing || top) cause = `<div class="finding warn"><span class="dot">!</span><div>
      <div class="ftitle">${doing ? `A thread principal estava em ${esc(doing.name.split(".").slice(-2).join("."))}` : `Mais presente neste tick: ${esc(top.name)}`}</div>
      <div class="muted">${doing ? `${pct(doing.share)} das amostras do pico passam por <span class="mono">${esc(doing.name)}</span>. ` : ""}${top ? `Componente com mais tempo: ${esc(top.name)} (${pct(top.samples / trace.samples)}).` : ""}</div></div></div>`;
  }

  $app.innerHTML = `
    <div class="report-head"><div><div class="muted small">Pico de lag</div><div class="rtitle">Tick #${fmt(tick, 0)} · ${fmt(micros / 1000, 0)} ms</div></div>
      <a class="btn" href="#/r/${r.id}/spikes">‹ Todos os picos</a></div>
    ${cause ? `<section class="block">${cause}</section>` : ""}
    <section class="block">${summary}</section>
    <section class="block"><div class="grid g2">
      ${card("Ticks em volta", ticksBars(before, Math.min(40, tick)), "40 antes, 20 depois")}
      ${card("MSPT nos segundos em volta", chart(x, [
        { name: "máximo", values: column(ctx, "msptMax"), color: css("--c2") },
        { name: "média", values: column(ctx, "msptAvg"), color: css("--local-ink") },
      ], { unit: " ms", threshold: 50, marks: [{ x: at, label: "este pico", color: css("--danger") }] }))}
    </div></section>
    <section class="block">${trace && trace.samples
      ? card("O que a thread principal fazia", `<div id="flame"></div>`, `${fmt(trace.samples, 0)} amostras durante o tick`)
      : card("O que a thread principal fazia", `<p class="muted">Nenhuma amostra de CPU caiu dentro deste tick${trace ? "" : " (o relatório guarda as amostras dos 300 maiores picos)"}. Picos curtos podem não ter amostra; picos sem CPU (servidor parado esperando) costumam ser GC, disco ou trava.</p>`)}</section>`;
  bindCharts();
  if (trace && trace.samples) mountFlame(document.getElementById("flame"), { report: r, thread: { ...trace, name: "pico" }, intervalMs: r.meta.intervalMs, tip: $tip });
}

function ticksBars(micros, highlight) {
  const max = Math.max(50000, ...micros);
  return `<div class="ticks">${micros.map((us, i) =>
    `<i title="${fmt(us / 1000, 1)} ms" class="${i === highlight ? "this" : us > 50000 ? "slow" : ""}" style="height:${Math.max(2, (us / max) * 100)}%"></i>`).join("")}
    <span class="limit" style="bottom:${(50000 / max) * 100}%"></span></div>`;
}

// ---------------------------------------------------------------- compare two reports
function renderCompare(a, b) {
  const metrics = (r) => {
    const gc = r.gc.reduce((s, g) => s + g.pauseMs, 0);
    return {
      "TPS médio": [avg(column(r, "tps")), 2, true],
      "MSPT médio (ms)": [r.ticks.avg / 1000, 2, false],
      "MSPT p95 (ms)": [r.ticks.percentiles.p95 / 1000, 1, false],
      "MSPT p99 (ms)": [r.ticks.percentiles.p99 / 1000, 1, false],
      "Pior tick (ms)": [r.ticks.percentiles.max / 1000, 0, false],
      "Picos > 50 ms por minuto": [r.ticks.spikes.length / Math.max(1 / 60, r.meta.durationMs / 60000), 2, false],
      "Pausas do GC (% do tempo)": [(gc / Math.max(1, r.meta.durationMs)) * 100, 2, false],
      "Heap médio (MB)": [avg(column(r, "heapUsed")) / 1048576, 0, false],
      "CPU do servidor (%)": [avg(column(r, "cpuProcess").filter((v) => v >= 0)) * 100, 1, false],
      "Entidades (média)": [avg(column(r, "entities")), 0, null],
      "Chunks (média)": [avg(column(r, "chunks")), 0, null],
      "Jogadores (média)": [avg(column(r, "players")), 1, null],
    };
  };
  const ma = metrics(a), mb = metrics(b);
  const rows = Object.keys(ma).map((k) => {
    const [va, d, higherBetter] = ma[k], [vb] = mb[k];
    const diff = va ? (vb - va) / Math.abs(va) : 0;
    const better = higherBetter == null || Math.abs(diff) < 0.03 ? "" : (diff > 0) === higherBetter ? "good" : "bad";
    return `<tr><td>${k}</td><td class="num">${fmt(va, d)}</td><td class="num">${fmt(vb, d)}</td>
      <td class="num"><span class="pill ${better}">${diff > 0 ? "+" : ""}${pct(diff)}</span></td></tr>`;
  }).join("");

  // where the main thread time moved: share of each method (self) in A vs B
  const share = (r) => {
    const th = r.threads.find((x) => x.name === "Server thread");
    const m = new Map();
    if (!th) return m;
    for (let i = 1; i < th.frame.length; i++) if (th.self[i]) { const n = r.frames[th.frame[i]]; m.set(n, (m.get(n) || 0) + th.self[i] / th.samples); }
    return m;
  };
  const sa = share(a), sb = share(b);
  const names = new Set([...sa.keys(), ...sb.keys()]);
  const moved = [...names].map((n) => [n, sa.get(n) || 0, sb.get(n) || 0]).sort((x, y) => Math.abs(y[2] - y[1]) - Math.abs(x[2] - x[1])).slice(0, 30);
  const owners = (r) => {
    const th = r.threads.find((x) => x.name === "Server thread");
    return th ? new Map(timeByOwner(r, th).map((o) => [o.name, o.samples / th.samples])) : new Map();
  };
  const oa = owners(a), ob = owners(b);
  const ownerRows = [...new Set([...oa.keys(), ...ob.keys()])].map((n) => [n, oa.get(n) || 0, ob.get(n) || 0])
    .sort((x, y) => Math.max(y[1], y[2]) - Math.max(x[1], x[2])).slice(0, 20);
  const diffCell = (va, vb) => { const d = vb - va; return `<span class="pill ${Math.abs(d) < 0.01 ? "" : d < 0 ? "good" : "bad"}">${d > 0 ? "+" : ""}${fmt(d * 100, 1)} p.p.</span>`; };

  const xa = column(a, "t"), xb = column(b, "t");
  $app.innerHTML = `
    <div class="report-head"><div><div class="muted small">Comparação</div>
      <div class="rtitle"><a href="#/r/${a.id}">${idDate(a.id).toLocaleString("pt-BR")}</a> → <a href="#/r/${b.id}">${idDate(b.id).toLocaleString("pt-BR")}</a></div></div></div>
    <section class="block">${card("Antes e depois", `<table><tr><th>Métrica</th><th class="num">Antes</th><th class="num">Depois</th><th class="num">Diferença</th></tr>${rows}</table>
      <p class="muted small">Verde = melhorou, vermelho = piorou. Diferenças abaixo de 3% são ruído. Compare sessões com carga parecida (jogadores, entidades).</p>`)}</section>
    <section class="block"><div class="grid g2">
      ${card("MSPT: antes", chart(xa, [{ name: "média", values: column(a, "msptAvg"), color: css("--muted") }, { name: "máximo", values: column(a, "msptMax"), color: css("--c2") }], { unit: " ms", threshold: 50 }))}
      ${card("MSPT: depois", chart(xb, [{ name: "média", values: column(b, "msptAvg"), color: css("--local-ink") }, { name: "máximo", values: column(b, "msptMax"), color: css("--c2") }], { unit: " ms", threshold: 50 }))}
    </div></section>
    <section class="block"><div class="grid g2">
      ${card("Plugins e componentes", `<table><tr><th>Quem</th><th class="num">Antes</th><th class="num">Depois</th><th class="num">Mudança</th></tr>${ownerRows.map(([n, va, vb]) =>
        `<tr><td>${esc(n)}</td><td class="num">${pct(va)}</td><td class="num">${pct(vb)}</td><td class="num">${diffCell(va, vb)}</td></tr>`).join("")}</table>`, "parte da thread principal")}
      ${card("Métodos que mais mudaram", `<div class="scroll"><table><tr><th>Método</th><th class="num">Antes</th><th class="num">Depois</th><th class="num">Mudança</th></tr>${moved.map(([n, va, vb]) => {
        const [pkg, name] = splitFrame(n);
        return `<tr><td class="name mono"><span class="muted">${esc(pkg)}</span>${esc(name)}</td><td class="num">${pct(va)}</td><td class="num">${pct(vb)}</td><td class="num">${diffCell(va, vb)}</td></tr>`;
      }).join("")}</table></div>`, "tempo próprio, thread principal")}
    </div></section>`;
  bindCharts();
}

// ---------------------------------------------------------------- charts (SVG, no library)
const charts = [];
function chart(x, series, opt) {
  const id = "c" + Math.random().toString(36).slice(2);
  charts.push({ id, x, series, opt });
  const legend = series.map((s) => `<span style="--c:${s.color}">${esc(s.name)}</span>`).join("");
  return `<svg class="chart" id="${id}" preserveAspectRatio="none"></svg><div class="legend">${legend}</div>`;
}

function bindCharts() {
  for (const c of charts.splice(0)) drawChart(document.getElementById(c.id), c);
}

function drawChart(svg, { x, series, opt }) {
  if (!svg) return;
  if (!x.length) { svg.outerHTML = `<p class="muted">Sem dados neste intervalo.</p>`; return; }
  const W = svg.clientWidth || 600, H = svg.clientHeight || 220, L = 52, R = 10, T = 10, B = 22;
  svg.setAttribute("viewBox", `0 0 ${W} ${H}`);
  const xfmt = opt.xfmt || ((v) => dur(v * 1000));
  const all = series.flatMap((s) => s.values).filter((v) => v != null);
  const min = opt.min ?? Math.min(0, ...all), max = opt.max ?? Math.max(1e-9, ...all, opt.threshold ?? 0) * 1.08;
  const x0 = x[0] ?? 0, x1 = x[x.length - 1] ?? 1;
  const sx = (v) => L + ((v - x0) / Math.max(1e-9, x1 - x0)) * (W - L - R);
  const sy = (v) => T + (1 - (v - min) / Math.max(1e-9, max - min)) * (H - T - B);
  const f = opt.format || ((v) => fmt(v, v < 10 ? 1 : 0) + (opt.unit || ""));
  let out = `<g class="grid">`;
  for (let k = 0; k <= 4; k++) {
    const v = min + ((max - min) * k) / 4, y = sy(v);
    out += `<line x1="${L}" x2="${W - R}" y1="${y}" y2="${y}"/><text x="${L - 6}" y="${y + 4}" text-anchor="end">${esc(f(v))}</text>`;
  }
  out += `</g><text x="${L}" y="${H - 4}">${esc(xfmt(x0))}</text><text x="${W - R}" y="${H - 4}" text-anchor="end">${esc(xfmt(x1))}</text>`;
  if (opt.threshold != null) out += `<line x1="${L}" x2="${W - R}" y1="${sy(opt.threshold)}" y2="${sy(opt.threshold)}" stroke="${css("--danger")}" stroke-dasharray="4 4" opacity=".7"/>`;
  for (const m of opt.marks || []) {
    if (m.x < x0 || m.x > x1) continue;
    out += `<line class="${m.href ? "mark-link" : ""}" data-href="${m.href || ""}" x1="${sx(m.x)}" x2="${sx(m.x)}" y1="${T}" y2="${H - B}" stroke="${m.color || css("--warn")}" stroke-width="${m.href ? 3 : 1}" opacity="${m.href ? 0.45 : 0.35}"/>`;
  }
  for (const s of series) {
    const step = Math.max(1, Math.floor(x.length / (W - L - R)));
    let d = "", pen = false;
    for (let k = 0; k < x.length; k += step) {
      let v = null; // keep the extreme of each pixel: the highest, or the lowest for TPS; null = gap in the line
      for (let j = k; j < Math.min(x.length, k + step); j++) if (s.values[j] != null) v = v == null ? s.values[j] : opt.low ? Math.min(v, s.values[j]) : Math.max(v, s.values[j]);
      if (v == null) { pen = false; continue; }
      const p = sx(x[k]).toFixed(1) + " " + sy(Math.min(v, max)).toFixed(1);
      d += pen ? "L" + p : `M${p}L${p}`; // a lone point still shows as a dot
      pen = true;
    }
    out += `<path d="${d}" fill="none" stroke="${s.color}" stroke-width="1.6" stroke-linejoin="round" stroke-linecap="round"/>`;
  }
  out += `<line class="cursor" x1="0" x2="0" y1="${T}" y2="${H - B}" stroke="${css("--muted")}" opacity="0"/>`;
  svg.innerHTML = out;
  const cursor = svg.querySelector(".cursor");
  const nearMark = (k) => (opt.marks || []).filter((m) => Math.abs(m.x - x[k]) < Math.max(1, (x1 - x0) / 200));
  svg.onmousemove = (e) => {
    const rect = svg.getBoundingClientRect();
    const px = ((e.clientX - rect.left) / rect.width) * W;
    const k = Math.max(0, Math.min(x.length - 1, x.findIndex((v) => sx(v) >= px) === -1 ? x.length - 1 : x.findIndex((v) => sx(v) >= px)));
    cursor.setAttribute("x1", sx(x[k])); cursor.setAttribute("x2", sx(x[k])); cursor.setAttribute("opacity", ".6");
    const marks = nearMark(k);
    svg.style.cursor = marks.some((m) => m.href) ? "pointer" : "";
    $tip.innerHTML = `<b>${esc(xfmt(x[k]))}</b>` + series.map((s) => `<div><span style="color:${s.color}">●</span> ${esc(s.name)}: <b>${s.values[k] == null ? "sem dados" : esc(f(s.values[k]))}</b></div>`).join("")
      + marks.slice(0, 4).map((m) => `<div class="muted">${esc(m.label)}${m.href ? " · clique para abrir" : ""}</div>`).join("");
    $tip.hidden = false;
    $tip.style.left = Math.min(innerWidth - $tip.offsetWidth - 8, e.clientX + 14) + "px";
    $tip.style.top = e.clientY + 14 + "px";
    svg.onclick = () => { const m = marks.find((mm) => mm.href); if (m) location.hash = m.href; };
  };
  svg.onmouseleave = () => { $tip.hidden = true; cursor.setAttribute("opacity", "0"); };
}

function histogram(micros) {
  const edges = [5, 10, 20, 30, 40, 50, 75, 100, 200, 500, Infinity];
  const counts = new Array(edges.length).fill(0);
  for (const us of micros) { const ms = us / 1000; counts[edges.findIndex((e) => ms < e)]++; }
  const max = Math.max(1, ...counts), total = Math.max(1, micros.length);
  return `<table>${counts.map((n, k) => {
    const label = k === 0 ? `< ${edges[0]} ms` : edges[k] === Infinity ? `≥ ${edges[k - 1]} ms` : `${edges[k - 1]}–${edges[k]} ms`;
    return `<tr><td class="num" style="width:90px">${label}</td><td><div class="bar"><i style="width:${(n / max) * 100}%${edges[k] > 50 ? ";background:var(--danger)" : ""}"></i></div></td>
      <td class="num" style="width:120px">${fmt(n, 0)} <span class="muted">(${pct(n / total)})</span></td></tr>`;
  }).join("")}</table>`;
}

// what the live and history pages need from here
const ui = { esc, fmt, pct, bytes, dur, css, level, card, stat, chart, bindCharts, drawChart, api, apiText, post, isAuto, idDate };

let resizeTimer, lastWidth = innerWidth;
window.addEventListener("resize", () => {
  if (innerWidth === lastWidth) return; // phones resize the height when the address bar hides
  lastWidth = innerWidth;
  clearTimeout(resizeTimer);
  resizeTimer = setTimeout(() => { lastView = ""; route(); }, 250);
});
route();
