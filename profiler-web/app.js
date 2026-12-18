// Dream Profiler viewer. No dependencies: the server serves these files from its jar.
const $app = document.getElementById("app");
const $crumbs = document.getElementById("crumbs");
const $tip = document.getElementById("tip");

// ---------------------------------------------------------------- theme
document.getElementById("theme").addEventListener("click", () => {
  const next = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
  document.documentElement.dataset.theme = next;
  localStorage.setItem("dp-theme", next);
  route(); // charts read colors from CSS
});

// ---------------------------------------------------------------- token + routing
function readToken() {
  const m = location.hash.match(/[?&]t=([0-9a-f]+)/);
  if (m) {
    sessionStorage.setItem("dp-token", m[1]);
    history.replaceState(null, "", location.pathname + location.hash.replace(/[?&]t=[0-9a-f]+/, ""));
  }
  return sessionStorage.getItem("dp-token") || "";
}
const token = readToken();

async function api(path) {
  const res = await fetch("api/" + path, { headers: { "X-Dream-Token": token } });
  if (res.status === 401) throw new Error("Token inválido ou ausente. Abra o link gerado por /dream profiler open.");
  if (!res.ok) throw new Error("Erro " + res.status + " ao carregar " + path);
  return res.json();
}

window.addEventListener("hashchange", () => { readToken(); route(); });
const cache = new Map();

async function route() {
  const hash = location.hash.replace(/^#/, "");
  const m = hash.match(/^\/r\/(\d{8}-\d{6})/);
  try {
    if (m) {
      $crumbs.innerHTML = `<a href="#/">Relatórios</a> / ${m[1]}`;
      if (!cache.has(m[1])) {
        $app.innerHTML = `<p class="muted pad">Carregando relatório ${m[1]}…</p>`;
        cache.set(m[1], await api("reports/" + m[1]));
      }
      renderReport(cache.get(m[1]));
    } else {
      $crumbs.textContent = "Relatórios";
      renderList(await api("reports"));
    }
  } catch (e) {
    $app.innerHTML = `<div class="card error">${esc(e.message)}</div>`;
  }
}

// ---------------------------------------------------------------- helpers
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
const fmt = (n, d = 1) => (n == null || isNaN(n) ? "–" : Number(n).toLocaleString("pt-BR", { maximumFractionDigits: d, minimumFractionDigits: 0 }));
const pct = (f, d = 1) => fmt(f * 100, d) + "%";
function bytes(b) {
  if (b == null) return "–";
  const u = ["B", "KB", "MB", "GB", "TB"];
  let i = 0;
  while (Math.abs(b) >= 1024 && i < u.length - 1) { b /= 1024; i++; }
  return fmt(b, i < 2 ? 0 : 1) + " " + u[i];
}
function dur(ms) {
  const s = Math.round(ms / 1000);
  if (s < 60) return s + " s";
  const m = Math.floor(s / 60);
  return m < 60 ? `${m} min ${s % 60} s` : `${Math.floor(m / 60)} h ${m % 60} min`;
}
const css = (name) => getComputedStyle(document.documentElement).getPropertyValue(name).trim();
const level = (v, good, warn) => (v <= good ? "good" : v <= warn ? "warn" : "bad");
function idDate(id) {
  const [d, t] = id.split("-");
  return new Date(+d.slice(0, 4), +d.slice(4, 6) - 1, +d.slice(6, 8), +t.slice(0, 2), +t.slice(2, 4), +t.slice(4, 6));
}
const card = (title, body, extra = "") => `<div class="card"><h2>${title}${extra ? `<small>${extra}</small>` : ""}</h2>${body}</div>`;
const stat = (label, value, hint = "", cls = "") =>
  `<div class="card stat ${cls}"><div class="label">${label}</div><div class="value">${value}</div>${hint ? `<div class="hint">${hint}</div>` : ""}</div>`;
function splitFrame(f) {
  const i = f.lastIndexOf(".", f.lastIndexOf(".") - 1);
  return i < 0 ? ["", f] : [f.slice(0, i + 1), f.slice(i + 1)];
}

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
    `<a class="report" href="#/r/${r.id}"><span><b>${idDate(r.id).toLocaleString("pt-BR")}</b> <span class="muted mono">${r.id}</span></span>
     <span class="muted">${bytes(r.size)}</span></a>`).join("")}</div>`, `${data.reports.length} salvos`);
}

// ---------------------------------------------------------------- report
function column(r, name) {
  const i = r.seconds.columns.indexOf(name);
  return r.seconds.rows.map((row) => row[i]);
}

function renderReport(r) {
  const t = r.ticks, p = t.percentiles, meta = r.meta, sys = r.system;
  const secs = r.seconds.rows.length;
  const tps = column(r, "tps"), heap = column(r, "heapUsed"), cpu = column(r, "cpuProcess");
  const avgTps = tps.length ? tps.reduce((a, b) => a + b, 0) / tps.length : 0;
  const gcPause = r.gc.reduce((a, g) => a + g.pauseMs, 0);
  const server = r.threads.find((x) => x.name === "Server thread");
  const totalSamples = r.threads.reduce((a, x) => a + x.samples, 0);

  const summary = `<div class="grid g4">
    ${stat("Duração", dur(meta.durationMs), `${fmt(t.count, 0)} ticks · ${secs} s de série`)}
    ${stat("TPS médio", fmt(avgTps, 2), "ideal: 20", level(20 - avgTps, 0.3, 2))}
    ${stat("MSPT médio", fmt(t.avg / 1000, 2) + " ms", "limite de um tick: 50 ms", level(t.avg / 1000, 30, 50))}
    ${stat("MSPT p95 / p99", `${fmt(p.p95 / 1000, 1)} / ${fmt(p.p99 / 1000, 1)}`, "ms; 95% e 99% dos ticks abaixo disso", level(p.p99 / 1000, 40, 50))}
    ${stat("Pior tick", fmt(p.max / 1000, 0) + " ms", `${t.spikes.length} ticks acima de 50 ms`, level(p.max / 1000, 50, 200))}
    ${stat("Pausas do GC", fmt(gcPause, 0) + " ms", `${r.gc.length} coletas · ${pct(gcPause / Math.max(1, meta.durationMs), 2)} do tempo`, level(gcPause / Math.max(1, meta.durationMs), 0.01, 0.05))}
    ${stat("Heap (pico)", bytes(Math.max(0, ...heap)), `máximo: ${bytes(sys.maxHeap)}`, level(Math.max(0, ...heap) / sys.maxHeap, 0.7, 0.9))}
    ${stat("CPU do servidor", pct(cpu.length ? cpu.reduce((a, b) => a + b, 0) / cpu.length : 0), `${sys.cores} núcleos · máquina ${pct(avg(column(r, "cpuMachine")))}`)}
  </div>`;

  const x = column(r, "t");
  const charts = `<div class="grid g2">
    ${card("Tempo por tick (MSPT)", chart(x, [
      { name: "máximo no segundo", values: column(r, "msptMax"), color: css("--c2") },
      { name: "média no segundo", values: column(r, "msptAvg"), color: css("--local-ink") },
    ], { unit: " ms", threshold: 50 }), "por segundo")}
    ${card("TPS", chart(x, [{ name: "TPS", values: tps, color: css("--remote") }], { unit: "", min: 0, max: 21, threshold: 20 }))}
    ${card("Memória (heap)", chart(x, [
      { name: "reservado", values: column(r, "heapCommitted"), color: css("--muted") },
      { name: "em uso", values: heap, color: css("--c1") },
    ], { format: bytes, marks: r.gc.map((g) => ({ x: g.t / 1000, label: `${g.name}: ${fmt(g.pauseMs, 1)} ms (${g.cause})` })) }), "linhas: coletas do GC")}
    ${card("CPU", chart(x, [
      { name: "máquina", values: column(r, "cpuMachine").map((v) => v * 100), color: css("--muted") },
      { name: "servidor", values: cpu.map((v) => v * 100), color: css("--c3") },
    ], { unit: "%", min: 0, max: 100 }))}
    ${card("Mundo", chart(x, [
      { name: "entidades", values: column(r, "entities"), color: css("--c2") },
      { name: "chunks carregados", values: column(r, "chunks"), color: css("--c4") },
    ], {}), `${fmt(Math.max(0, ...column(r, "players")), 0)} jogadores no pico`)}
    ${card("Distribuição dos ticks", histogram(t.micros), "quantos ticks em cada faixa de tempo")}
  </div>`;

  const hot = server ? hotMethods(r, server) : "<p class='muted'>Sem amostras da thread principal.</p>";
  const threads = `<table><tr><th>Thread</th><th class="num">Amostras</th><th>Parte do total</th></tr>${r.threads.slice(0, 25).map((th) =>
    `<tr><td class="name">${esc(th.name)}</td><td class="num">${fmt(th.samples, 0)}</td>
     <td><div class="bar"><i style="width:${(th.samples / Math.max(1, totalSamples)) * 100}%"></i></div></td></tr>`).join("")}</table>`;

  const allocTotal = r.allocations.byClass.reduce((a, x) => a + x[1], 0);
  const allocs = `<div class="scroll"><table><tr><th>Classe</th><th class="num">Alocado</th><th>%</th></tr>${r.allocations.byClass.slice(0, 60).map(([c, b]) =>
    `<tr><td class="name mono">${esc(c)}</td><td class="num">${bytes(b)}</td><td><div class="bar"><i style="width:${(b / Math.max(1, allocTotal)) * 100}%"></i></div></td></tr>`).join("")}</table></div>`;
  const locks = r.locks.length
    ? `<table><tr><th>Monitor</th><th class="num">Esperas</th><th class="num">Total</th><th class="num">Maior</th></tr>${r.locks.slice(0, 30).map(([c, n, total, max]) =>
      `<tr><td class="name mono">${esc(c)}</td><td class="num">${fmt(n, 0)}</td><td class="num">${fmt(total, 1)} ms</td><td class="num">${fmt(max, 1)} ms</td></tr>`).join("")}</table>`
    : "<p class='muted'>Nenhuma thread esperou mais de 5 ms por uma trava.</p>";
  const spikes = t.spikes.length
    ? `<div class="scroll"><table><tr><th>Quando</th><th class="num">Tick</th><th class="num">Duração</th></tr>${t.spikes.slice().sort((a, b) => b[2] - a[2]).slice(0, 100).map(([i, ms, us]) =>
      `<tr><td>${dur(ms)} após o início</td><td class="num">#${fmt(i, 0)}</td><td class="num"><span class="pill ${level(us / 1000, 50, 200)}">${fmt(us / 1000, 0)} ms</span></td></tr>`).join("")}</table></div>`
    : "<p class='muted'>Nenhum tick passou de 50 ms. 👌</p>";
  const gcs = r.gc.length
    ? `<div class="scroll"><table><tr><th>Quando</th><th>Coletor</th><th>Causa</th><th class="num">Pausa</th><th class="num">Maior pausa</th></tr>${r.gc.map((g) =>
      `<tr><td>${dur(g.t)}</td><td>${esc(g.name)}</td><td class="muted">${esc(g.cause)}</td><td class="num">${fmt(g.pauseMs, 1)} ms</td><td class="num">${fmt(g.longestPauseMs, 1)} ms</td></tr>`).join("")}</table></div>`
    : "<p class='muted'>Nenhuma coleta durante a sessão.</p>";
  const plugins = `<table><tr><th>Plugin</th><th>Versão</th><th>Estado</th></tr>${r.plugins.map((pl) =>
    `<tr><td>${esc(pl.name)}</td><td class="mono">${esc(pl.version)}</td><td><span class="pill ${pl.enabled ? "good" : "bad"}">${pl.enabled ? "ativo" : "desativado"}</span></td></tr>`).join("") || "<tr><td class='muted'>Nenhum</td></tr>"}</table>`;
  const worlds = `<table><tr><th>Mundo</th><th class="num">Jogadores</th><th class="num">Entidades</th><th class="num">Block entities</th><th class="num">Chunks</th></tr>${r.worlds.map((w) =>
    `<tr><td>${esc(w.name)} <span class="muted">${esc(w.env)}</span></td><td class="num">${fmt(w.players, 0)}</td><td class="num">${fmt(w.entities, 0)}</td><td class="num">${fmt(w.tileEntities, 0)}</td><td class="num">${fmt(w.chunks, 0)}</td></tr>`).join("")}</table>`;
  const system = `<table>
    <tr><td class="muted">Servidor</td><td>${esc(meta.server)}</td></tr>
    <tr><td class="muted">Template</td><td>${esc(meta.template)}</td></tr>
    <tr><td class="muted">Java</td><td>${esc(sys.java)} · ${esc(sys.vm)} (${esc(sys.vendor)})</td></tr>
    <tr><td class="muted">Sistema</td><td>${esc(sys.os)} · ${sys.cores} núcleos · ${bytes(sys.memory)} de RAM</td></tr>
    <tr><td class="muted">Heap máximo</td><td>${bytes(sys.maxHeap)} · GC: ${esc(sys.gc.join(", "))}</td></tr>
    <tr><td class="muted">Distâncias</td><td>visão ${meta.viewDistance} · simulação ${meta.simulationDistance}</td></tr>
    <tr><td class="muted">Sessão</td><td>${esc(meta.startedBy)} · ${new Date(meta.start).toLocaleString("pt-BR")} · ${esc(meta.stopReason)} · amostra a cada ${meta.intervalMs} ms</td></tr>
    <tr><td class="muted">Flags da JVM</td><td class="mono">${sys.flags.map(esc).join(" ") || "–"}</td></tr></table>`;

  $app.innerHTML = `
    <section class="block"><h1>Resumo</h1>${summary}</section>
    <section class="block"><h1>Ao longo do tempo</h1>${charts}</section>
    <section class="block"><h1>CPU: onde o tempo foi gasto</h1>
      <div class="grid g2">${card("Métodos mais pesados na thread principal", hot, "tempo próprio")}${card("Threads", threads, fmt(totalSamples, 0) + " amostras")}</div>
      <div style="margin-top:14px">${card("Árvore de chamadas", `<div class="tree" id="tree"></div>`, `<select id="thread">${r.threads.map((th, i) => `<option value="${i}">${esc(th.name)}</option>`).join("")}</select>`)}</div>
    </section>
    <section class="block"><h1>Picos de lag</h1><div class="grid g2">${card("Ticks acima de 50 ms", spikes, `${t.spikes.length} picos`)}${card("Coletas de lixo (GC)", gcs, `${r.gc.length} coletas`)}</div></section>
    <section class="block"><h1>Memória e travas</h1><div class="grid g2">${card("O que mais aloca memória", allocs, bytes(allocTotal) + " amostrados")}${card("Esperas por travas (locks)", locks)}</div></section>
    <section class="block"><h1>Servidor</h1><div class="grid g2">${card("Sistema", system)}${card("Mundos", worlds)}</div>
      <div style="margin-top:14px">${card("Plugins", plugins, r.plugins.length + " plugins")}</div></section>`;

  bindCharts();
  const select = document.getElementById("thread");
  const drawTree = () => renderTree(document.getElementById("tree"), r, r.threads[+select.value]);
  select.addEventListener("change", drawTree);
  drawTree();
}

const avg = (a) => (a.length ? a.reduce((x, y) => x + y, 0) / a.length : 0);

function hotMethods(r, th) {
  const self = new Map();
  for (let i = 1; i < th.frame.length; i++) if (th.self[i]) self.set(th.frame[i], (self.get(th.frame[i]) || 0) + th.self[i]);
  const rows = [...self.entries()].sort((a, b) => b[1] - a[1]).slice(0, 40);
  return `<div class="scroll"><table><tr><th>Método</th><th class="num">Tempo</th><th>%</th></tr>${rows.map(([f, n]) => {
    const [pkg, name] = splitFrame(r.frames[f]);
    const ms = n * r.meta.intervalMs;
    return `<tr><td class="name mono"><span class="muted">${esc(pkg)}</span>${esc(name)}</td><td class="num">${fmt(ms / 1000, 1)} s</td>
      <td><div class="bar"><i style="width:${(n / Math.max(1, th.samples)) * 100}%"></i></div></td></tr>`;
  }).join("")}</table></div>`;
}

// call tree: children lists built once per thread, rows rendered lazily on expand
function renderTree(el, r, th) {
  if (!th) { el.innerHTML = "<p class='muted'>Sem amostras.</p>"; return; }
  if (!th.kids) {
    th.kids = Array.from({ length: th.frame.length }, () => []);
    for (let i = 1; i < th.frame.length; i++) th.kids[th.parent[i]].push(i);
    for (const k of th.kids) k.sort((a, b) => th.total[b] - th.total[a]);
  }
  const total = Math.max(1, th.total[0]);
  el.innerHTML = "";
  const add = (parentEl, node, depth) => {
    const kids = th.kids[node];
    const row = document.createElement("div");
    row.className = "row";
    const [pkg, name] = splitFrame(r.frames[th.frame[node]] ?? "");
    const share = th.total[node] / total;
    row.innerHTML = `<div class="fn" style="padding-left:${depth * 14}px" title="${esc(r.frames[th.frame[node]])}">
      <span class="tog">${kids.length ? "▸" : ""}</span><span class="pkg">${esc(pkg)}</span>${esc(name)}</div>
      <div class="num">${pct(share)}</div><div class="bar"><i style="width:${share * 100}%"></i></div>`;
    parentEl.appendChild(row);
    const box = document.createElement("div");
    parentEl.appendChild(box);
    let open = false;
    const toggle = () => {
      open = !open;
      row.querySelector(".tog").textContent = kids.length ? (open ? "▾" : "▸") : "";
      if (open && !box.childElementCount) for (const k of kids) if (th.total[k] / total >= 0.001) add(box, k, depth + 1);
      box.hidden = !open;
    };
    if (kids.length) row.addEventListener("click", toggle);
    // open the dominant path automatically
    if (kids.length && share >= 0.25 && depth < 40) toggle();
  };
  for (const k of th.kids[0]) if (th.total[k] / total >= 0.001) add(el, k, 0);
}

// ---------------------------------------------------------------- charts (SVG, no library)
const charts = [];
function chart(x, series, opt) {
  const id = "c" + charts.length;
  charts.push({ id, x, series, opt });
  const legend = series.map((s) => `<span style="--c:${s.color}">${esc(s.name)}</span>`).join("");
  return `<svg class="chart" id="${id}" preserveAspectRatio="none"></svg><div class="legend">${legend}</div>`;
}

function bindCharts() {
  for (const c of charts.splice(0)) drawChart(document.getElementById(c.id), c);
}

function drawChart(svg, { x, series, opt }) {
  if (!svg) return;
  const W = svg.clientWidth || 600, H = svg.clientHeight || 220, L = 52, R = 10, T = 10, B = 22;
  svg.setAttribute("viewBox", `0 0 ${W} ${H}`);
  const all = series.flatMap((s) => s.values).filter((v) => v != null);
  let min = opt.min ?? Math.min(0, ...all), max = opt.max ?? Math.max(1e-9, ...all, opt.threshold ?? 0) * 1.08;
  const x0 = x[0] ?? 0, x1 = x[x.length - 1] ?? 1;
  const sx = (v) => L + ((v - x0) / Math.max(1e-9, x1 - x0)) * (W - L - R);
  const sy = (v) => T + (1 - (v - min) / Math.max(1e-9, max - min)) * (H - T - B);
  const f = opt.format || ((v) => fmt(v, v < 10 ? 1 : 0) + (opt.unit || ""));
  let out = `<g class="grid">`;
  for (let i = 0; i <= 4; i++) {
    const v = min + ((max - min) * i) / 4, y = sy(v);
    out += `<line x1="${L}" x2="${W - R}" y1="${y}" y2="${y}"/><text x="${L - 6}" y="${y + 4}" text-anchor="end">${esc(f(v))}</text>`;
  }
  out += `</g>`;
  out += `<text x="${L}" y="${H - 4}">0 s</text><text x="${W - R}" y="${H - 4}" text-anchor="end">${esc(dur((x1 - x0) * 1000))}</text>`;
  if (opt.threshold != null) out += `<line x1="${L}" x2="${W - R}" y1="${sy(opt.threshold)}" y2="${sy(opt.threshold)}" stroke="${css("--danger")}" stroke-dasharray="4 4" opacity=".7"/>`;
  for (const m of opt.marks || []) out += `<line x1="${sx(m.x)}" x2="${sx(m.x)}" y1="${T}" y2="${H - B}" stroke="${css("--warn")}" opacity=".35"/>`;
  for (const s of series) {
    // downsample to ~1 point per pixel, keeping the max of each bucket (spikes stay visible)
    const step = Math.max(1, Math.floor(x.length / (W - L - R)));
    let d = "";
    for (let i = 0; i < x.length; i += step) {
      let v = s.values[i];
      for (let j = i + 1; j < Math.min(x.length, i + step); j++) v = Math.max(v, s.values[j]);
      d += (d ? "L" : "M") + sx(x[i]).toFixed(1) + " " + sy(v).toFixed(1);
    }
    out += `<path d="${d}" fill="none" stroke="${s.color}" stroke-width="1.6" stroke-linejoin="round"/>`;
  }
  out += `<line class="cursor" x1="0" x2="0" y1="${T}" y2="${H - B}" stroke="${css("--muted")}" opacity="0"/>`;
  svg.innerHTML = out;
  const cursor = svg.querySelector(".cursor");
  svg.onmousemove = (e) => {
    const rect = svg.getBoundingClientRect();
    const px = ((e.clientX - rect.left) / rect.width) * W;
    let i = Math.round(((px - L) / (W - L - R)) * (x.length - 1));
    i = Math.max(0, Math.min(x.length - 1, i));
    cursor.setAttribute("x1", sx(x[i])); cursor.setAttribute("x2", sx(x[i])); cursor.setAttribute("opacity", ".6");
    const near = (opt.marks || []).filter((m) => Math.abs(m.x - x[i]) < 1).map((m) => `<div class="muted">${esc(m.label)}</div>`).join("");
    $tip.innerHTML = `<b>${dur(x[i] * 1000)}</b>` + series.map((s) => `<div><span style="color:${s.color}">●</span> ${esc(s.name)}: <b>${esc(f(s.values[i]))}</b></div>`).join("") + near;
    $tip.hidden = false;
    $tip.style.left = Math.min(innerWidth - $tip.offsetWidth - 8, e.clientX + 14) + "px";
    $tip.style.top = e.clientY + 14 + "px";
  };
  svg.onmouseleave = () => { $tip.hidden = true; cursor.setAttribute("opacity", "0"); };
}

function histogram(micros) {
  const edges = [5, 10, 20, 30, 40, 50, 75, 100, 200, 500, Infinity];
  const counts = new Array(edges.length).fill(0);
  for (const us of micros) { const ms = us / 1000; counts[edges.findIndex((e) => ms < e)]++; }
  const max = Math.max(1, ...counts), total = Math.max(1, micros.length);
  return `<table>${counts.map((n, i) => {
    const label = i === 0 ? `< ${edges[0]} ms` : edges[i] === Infinity ? `≥ ${edges[i - 1]} ms` : `${edges[i - 1]}–${edges[i]} ms`;
    return `<tr><td class="num" style="width:90px">${label}</td><td><div class="bar"><i style="width:${(n / max) * 100}%${edges[i] > 50 ? ";background:var(--danger)" : ""}"></i></div></td>
      <td class="num" style="width:120px">${fmt(n, 0)} <span class="muted">(${pct(n / total)})</span></td></tr>`;
  }).join("")}</table>`;
}

let resizeTimer;
window.addEventListener("resize", () => { clearTimeout(resizeTimer); resizeTimer = setTimeout(route, 200); });
route();
