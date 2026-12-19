// Dream Profiler viewer. No dependencies: the server serves these files from its jar. This file only finds the page to show.
import { esc, bytes, dur, fmt, idDate, isAuto, isBackground, isMemory, pill } from "./util.js";
import { api, readToken, report } from "./net.js";
import { renderReport } from "./report.js";
import { renderMemory } from "./memory.js";
import { renderCompare } from "./compare.js";
import { renderTuning } from "./tuning.js";
import { mountLive } from "./live.js";
import { renderHistory } from "./history.js";
import { renderPlan } from "./plan.js";
import { renderWeek } from "./week.js";

const $app = document.getElementById("app"), $crumbs = document.getElementById("crumbs"), $tip = document.getElementById("tip");
const ID = /^\d{8}-\d{6}(-auto|-mem|-bg)?$/;

document.getElementById("theme").addEventListener("click", () => {
  const next = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
  document.documentElement.dataset.theme = next;
  localStorage.setItem("dp-theme", next);
  route(); // charts read their colors from CSS
});

let live = null;
let visit = 0; // changes on every navigation: a slow answer must not paint over the page opened after it
async function route() {
  readToken();
  const parts = location.hash.replace(/^#/, "").replace(/\?.*$/, "").split("/").filter(Boolean), mine = ++visit, alive = () => mine === visit;
  const page = ["live", "history", "week", "plan", "tuning"].includes(parts[0]) ? parts[0] : "reports";
  document.querySelectorAll("#main-nav a").forEach((a) => (a.dataset.page === page ? a.setAttribute("aria-current", "page") : a.removeAttribute("aria-current")));
  $tip.hidden = true;
  if (page === "live" && live) { live.redraw(); return; }
  if (live) { live.stop(); live = null; }
  $crumbs.textContent = "";
  const loading = (text) => { if ($app.dataset.page !== location.hash.split("/").slice(0, 3).join("/")) { $app.innerHTML = `<p class="muted pad">${text}</p>`; delete $app.dataset.report; } $app.dataset.page = location.hash.split("/").slice(0, 3).join("/"); };
  try {
    if (page === "live") { delete $app.dataset.page; live = mountLive($app); return; }
    if (page === "history") { loading("Carregando histórico…"); await renderHistory($app, [1, 7, 30].includes(+parts[1]) ? +parts[1] : 1, alive); return; }
    if (page === "week") { loading("Somando a semana…"); await renderWeek($app, alive); return; }
    if (page === "plan") { loading("Carregando…"); await renderPlan($app, parts.slice(1), alive); return; }
    if (page === "tuning") { loading("Lendo as configurações…"); await renderTuning($app, alive); return; }
    if (parts[0] === "r" && ID.test(parts[1] || "")) {
      loading("Carregando relatório…");
      const r = await report(parts[1], () => { if (alive()) $app.innerHTML = `<p class="muted pad">O servidor ainda está gravando este relatório (inclui desenhar o terreno). Ele abre sozinho em alguns segundos…</p>`; });
      if (!alive()) return;
      if (r.kind === "memory") renderMemory($app, r); else await renderReport($app, r, parts.slice(2), alive);
      return;
    }
    if (parts[0] === "c" && ID.test(parts[1] || "") && ID.test(parts[2] || "")) {
      loading("Carregando os dois relatórios…");
      const [a, b] = await Promise.all([report(parts[1]), report(parts[2])]);
      if (alive()) renderCompare($app, a, b);
      return;
    }
    const data = await api("reports");
    if (alive()) { delete $app.dataset.page; renderList(data); }
  } catch (e) {
    if (alive()) { $app.innerHTML = `<div class="card error">${esc(e instanceof TypeError ? "Sem conexão com o servidor. Ele está ligado?" : e.message)}</div>`; delete $app.dataset.page; }
    if (!(e.status || e instanceof TypeError)) console.error(e);
  }
}

// ---------------------------------------------------------------- list
let kind = "all";
function renderList(data) {
  const kinds = { all: ["Todos", () => true], manual: ["Gravações", (r) => !isAuto(r.id) && !isMemory(r.id) && !isBackground(r.id)], background: ["Automáticas", (r) => isBackground(r.id)], auto: ["Caixa-preta", (r) => isAuto(r.id)], memory: ["Memória", (r) => isMemory(r.id)] };
  const running = data.running ? `<div class="finding good"><span class="dot" aria-hidden="true">●</span><div><div class="ftitle">Gravando agora</div><div class="muted">Iniciada por ${esc(data.running.startedBy)} · ${dur(data.running.elapsedSeconds * 1000)} · ${fmt(data.running.ticks, 0)} ticks. Pare em <a href="#/live">Ao vivo</a> ou com <code>/dream profiler stop</code>.</div></div></div>` : "";
  if (!data.reports.length) {
    $app.innerHTML = `<div class="stack">${running}<div class="card empty"><p><b>Nenhum relatório ainda.</b></p><p>Use <code>/dream profiler open</code> para ver o que já foi gravado sozinho, ou grave com <code>/dream profiler start</code>, espere o lag e pare com <code>/dream profiler stop</code>.<br>Ou ligue a caixa-preta (<code>profiler.black-box.enabled</code>), que grava sozinha.</p></div></div>`;
    return;
  }
  const list = data.reports.filter((r) => kinds[kind][1](r)), days = new Map();
  for (const r of list) { const d = idDate(r.id).toLocaleDateString("pt-BR", { weekday: "long", day: "numeric", month: "long" }); if (!days.has(d)) days.set(d, []); days.get(d).push(r); }
  $app.innerHTML = `<div class="report-head"><div><div class="muted small">Relatórios</div><div class="rtitle">${data.reports.length} salvos</div></div><div class="seg" id="kinds">${Object.entries(kinds).map(([k, [label, f]]) => `<button type="button" data-k="${k}" class="${k === kind ? "on" : ""}">${label} ${data.reports.filter(f).length}</button>`).join("")}</div></div>
    <div class="stack">${running}${[...days].map(([day, rs]) => `<div class="card"><h2>${esc(day)}</h2><div class="list">${rs.map((r) => `<div class="report">${isMemory(r.id) ? `<span class="nobox"></span>` : `<input type="checkbox" value="${r.id}" aria-label="Escolher para comparar">`}
      <a href="#/r/${r.id}"><b>${idDate(r.id).toLocaleTimeString("pt-BR")}</b> ${isAuto(r.id) ? pill("caixa-preta", "warn") : isMemory(r.id) ? pill("memória", "info") : isBackground(r.id) ? pill("automática") : pill("gravação")}</a><span class="muted">${bytes(r.size)}</span></div>`).join("")}</div></div>`).join("") || `<div class="card empty">Nenhum relatório deste tipo.</div>`}</div>
    <div class="dock" id="dock" hidden><span></span><button class="btn primary" id="compare" type="button">Comparar</button></div>`;
  document.querySelectorAll("#kinds button").forEach((b) => b.addEventListener("click", () => { kind = b.dataset.k; renderList(data); }));
  const boxes = [...$app.querySelectorAll("input[type=checkbox]")], picked = [], dock = document.getElementById("dock");
  boxes.forEach((box) => box.addEventListener("change", () => {
    if (box.checked) { picked.push(box.value); if (picked.length > 2) { const old = picked.shift(); boxes.find((b) => b.value === old).checked = false; } } else picked.splice(picked.indexOf(box.value), 1);
    dock.hidden = !picked.length;
    dock.querySelector("span").textContent = picked.length === 2 ? "Compara o mais antigo com o mais novo." : "Escolha mais um relatório para comparar.";
    document.getElementById("compare").disabled = picked.length !== 2;
  }));
  document.getElementById("compare").addEventListener("click", () => { const [a, b] = [...picked].sort(); location.hash = `#/c/${a}/${b}`; });
}

window.addEventListener("hashchange", route);
let resizeTimer, lastWidth = innerWidth;
window.addEventListener("resize", () => {
  if (innerWidth === lastWidth) return; // phones change the height when the address bar hides
  lastWidth = innerWidth;
  clearTimeout(resizeTimer);
  resizeTimer = setTimeout(route, 250);
});
route();
