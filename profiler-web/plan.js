// Planning pages: test a setting, time profiles, goals and how many players fit. The numbers come from planning.js.
import { esc, fmt, pct, avg, sum, css, dur, level, idDate, isAuto, isMemory, column, card, stat, pill, empty } from "./util.js";
import { line } from "./charts.js";
import { api, apiText, post, report } from "./net.js";
import { SETTINGS, tuning, settingItem, shownValue, control } from "./tuning.js";
import { parseMinutes, parseEvents } from "./trends.js";
import { METRICS, checkGoals, analyzeTest, capacity, playersAt } from "./planning.js";
import { playerCosts } from "./players.js";

const $ = (id) => document.getElementById(id);
const PAGES = [["tests", "Testar um ajuste"], ["profiles", "Perfis por horário"], ["goals", "Metas"], ["capacity", "Quantos jogadores cabem"]];
const DAYS = ["seg", "ter", "qua", "qui", "sex", "sáb", "dom"];
const name = (key) => SETTINGS[key]?.[0] || key;
let timer = null;

export async function renderPlan($app, parts, alive) {
  clearTimeout(timer);
  const page = PAGES.some(([id]) => id === parts[0]) ? parts[0] : "tests", [plans] = await Promise.all([api("plans"), tuning(true)]);
  if (!alive()) return;
  $app.innerHTML = `<div class="report-head"><div><div class="muted small">Planejar</div><div class="rtitle">${PAGES.find(([id]) => id === page)[1]}</div></div></div>
    <nav class="toc" aria-label="Planejar">${PAGES.map(([id, label]) => `<a href="#/plan/${id}"${id === page ? ' aria-current="page"' : ""}>${label}</a>`).join("")}</nav>
    ${plans.edit || page === "capacity" ? "" : `<div class="finding info"><span class="dot" aria-hidden="true">i</span><div><div class="ftitle">Somente leitura</div><div class="muted">Para criar por aqui, ligue <code>profiler.web.edit: true</code> no dream.yml e rode <code>/dream template reload</code>.</div></div></div>`}<div class="stack" id="plan" style="margin-top:14px"></div>`;
  await { tests: renderTests, profiles: renderProfiles, goals: renderGoals, capacity: renderCapacity }[page]($("plan"), plans, alive, parts);
}
const again = () => dispatchEvent(new HashChangeEvent("hashchange"));
/** Sends a change; errors appear next to the button. */
async function send(button, path, body, done) {
  button.disabled = true;
  try { await post("control/" + path, body); done ? done() : again(); } catch (e) { button.disabled = false; button.parentElement.querySelector(".tune-error")?.remove(); button.insertAdjacentHTML("afterend", `<span class="tune-error">${esc(e.message)}</span>`); }
}

// ---------------------------------------------------------------- tests
const VERDICT = { better: ["good", "Ficou mais leve"], worse: ["bad", "Ficou mais pesado"], same: ["info", "Sem diferença clara"], short: ["info", "Dados de menos"] };
function testResult(t, edit) {
  const a = analyzeTest(t), [tone, title] = VERDICT[a.verdict], now = settingItem(t.key)?.value;
  const text = a.verdict === "short" ? "O teste parou antes de medir os dois lados." : `${fmt(a.before, 2)} → ${fmt(a.after, 2)} ms por tick (${a.change > 0 ? "+" : ""}${pct(a.change)}, margem de ± ${fmt(2 * a.error, 2)} ms).`;
  return `<div class="finding ${tone}"><span class="dot" aria-hidden="true">${{ good: "✓", bad: "!", info: "i" }[tone]}</span><div><div class="ftitle">${title}: ${esc(name(t.key))}, ${esc(shownValue(t.from))} → ${esc(shownValue(t.to))}</div>
    <div class="muted">${text}${a.verdict === "same" ? " Com mais jogadores ou etapas mais longas, uma diferença pequena pode aparecer." : ""}${a.load.length ? ` <span class="catch">A quantidade de ${a.load.map((k) => (k === "players" ? "jogadores" : "entidades")).join(" e ")} mudou durante o teste: repita para confirmar.</span>` : ""}${t.end === "slow" ? ` <span class="catch">Interrompido: o TPS caiu demais com o valor novo.</span>` : t.end === "stopped" ? " Interrompido por alguém." : ""}</div>
    <div class="muted small">${new Date(t.t).toLocaleString("pt-BR")} · ${t.phases.length} etapas de ${fmt(t.length, 0)} s · o valor antigo voltou sozinho</div>
    <div class="factions">${edit && a.verdict !== "worse" && String(now).toLowerCase() !== String(t.to).toLowerCase() ? `<button class="btn ${a.verdict === "better" ? "primary" : ""} tiny" type="button" data-keep="${esc(t.key)}" data-value="${esc(t.to)}">Aplicar de vez</button>` : String(now).toLowerCase() === String(t.to).toLowerCase() ? pill("já aplicado", "good") : ""}<a class="btn tiny" href="#/plan/tests/${encodeURIComponent(t.key)}/${encodeURIComponent(t.to)}">Repetir</a></div></div></div>`;
}
async function renderTests(el, plans, alive, parts) {
  const items = (await tuning())?.items.filter((i) => SETTINGS[i.key]) || [], asked = decodeURIComponent(parts[1] || ""), first = items.find((i) => i.key === asked) || items[0], run = plans.running, done = [...plans.tests].reverse();
  if (run) {
    const step = run.phases.length, phase = run.phases[step - 1], left = (4 - step) * (run.length + 5) + run.length - phase.seconds.length + run.settling;
    el.innerHTML = card(`Testando: ${esc(name(run.key))}`, `<p><b>${esc(shownValue(run.from))} → ${esc(shownValue(run.to))}</b> · etapa ${step} de 4 (${phase.on ? "valor novo" : "valor atual"})${run.settling ? ", esperando o servidor assentar" : ""} · faltam uns ${dur(Math.max(0, left) * 1000)}</p><div class="phases">${[0, 1, 2, 3].map((i) => { const p = run.phases[i]; return `<div class="${i === 1 || i === 2 ? "on" : ""}"><i style="width:${p ? Math.min(100, (p.seconds.length / run.length) * 100) : 0}%"></i><span>${i === 1 || i === 2 ? "novo" : "atual"}${p?.seconds.length ? ` · ${fmt(avg(p.seconds), 1)} ms` : ""}</span></div>`; }).join("")}</div><div id="t-line"></div>${plans.edit ? `<p><button class="btn" type="button" id="t-stop">Parar e voltar ao valor atual</button></p>` : ""}<p class="muted small">Evite reiniciar ou mudar outras coisas agora. Gravações e perfis de horário esperam o teste acabar.</p>`);
    const all = run.phases.flatMap((p) => p.seconds.map((v) => [v, p.on]));
    if (all.length > 1) line($("t-line"), all.map((_, i) => i), [{ name: "valor atual", values: all.map(([v, on]) => (on ? null : v)), color: css("--c4") }, { name: "valor novo", values: all.map(([v, on]) => (on ? v : null)), color: css("--c2") }], { unit: " ms", height: 160 });
    $("t-stop")?.addEventListener("click", (e) => send(e.currentTarget, "test-stop", {}));
    timer = setTimeout(() => { if (alive()) again(); }, 2000);
  } else {
    el.innerHTML = plans.edit && first ? card("Novo teste", `<p class="muted">O servidor mede com o valor atual, depois duas vezes com o novo e de novo com o atual. Assim, uma mudança na carga não engana o resultado. No fim, o valor antigo volta sozinho.</p>
      <div class="form"><label>Configuração <select id="t-key">${items.map((i) => `<option value="${esc(i.key)}"${i === first ? " selected" : ""}>${esc(name(i.key))}</option>`).join("")}</select></label><label>Valor novo <span id="t-value"></span></label><label>Cada etapa <select id="t-length"><option value="30">30 s (rápido)</option><option value="60" selected>1 min</option><option value="180">3 min (mais preciso)</option><option value="300">5 min</option></select></label><button class="btn primary" type="button" id="t-go">Começar</button></div><p class="muted small" id="t-about"></p>`) : "";
    const value = () => {
      const i = items.find((x) => x.key === $("t-key").value), s = SETTINGS[i.key], opposite = i.type === "bool" ? String(i.value !== "true") : i.type === "choice" ? i.options.find((x) => x !== i.value) : i.value;
      $("t-value").innerHTML = control({ ...i, value: i.key === asked && parts[2] != null ? decodeURIComponent(parts[2]) : opposite }, true);
      $("t-about").innerHTML = `Agora: <b>${esc(shownValue(i.value))}</b>. ${esc(s[1])}${s[2] ? ` <span class="catch">Durante o teste: ${esc(s[2])}</span>` : ""}`;
    };
    if ($("t-key")) {
      value(); $("t-key").addEventListener("change", value);
      $("t-go").addEventListener("click", (e) => send(e.currentTarget, "test", { key: $("t-key").value, value: $("t-value").firstElementChild.value, seconds: +$("t-length").value }));
    }
  }
  el.insertAdjacentHTML("beforeend", `<h2 class="sub">Resultados</h2><div class="findings">${done.map((t) => testResult(t, plans.edit)).join("") || empty("Nenhum teste ainda.")}</div>`);
  el.querySelectorAll("[data-keep]").forEach((b) => b.addEventListener("click", () => send(b, "set", { key: b.dataset.keep, value: b.dataset.value })));
}

// ---------------------------------------------------------------- time profiles
async function renderProfiles(el, plans, alive, parts) {
  const items = (await tuning())?.items.filter((i) => SETTINGS[i.key]) || [], list = plans.profiles, edit = plans.edit, save = (button, next) => send(button, "plans", { profiles: next }, () => { location.hash = "#/plan/profiles"; again(); });
  const open = /^\d+$/.test(parts[1] || "") ? +parts[1] : parts[1] === "new" ? list.length : -1;
  el.innerHTML = `<p class="muted">Um perfil troca configurações em certos dias e horários e devolve tudo sozinho no fim. Nada é escrito no dream.yml. Horário do servidor: <b>${esc(plans.time.slice(11, 16))}</b>.</p>
    ${list.map((p, i) => `<div class="card profile"><div class="grow"><h2>${esc(p.name)} ${plans.active.includes(p.name) ? pill("valendo agora", "good") : p.on ? pill("esperando") : pill("desligado", "warn")}</h2><div>${esc(p.from)} às ${esc(p.to)} · ${p.days.length === 7 ? "todos os dias" : [...p.days].sort().map((d) => DAYS[d - 1]).join(", ")}${p.players ? ` · só com ${fmt(p.players, 0)} jogadores ou mais` : ""}</div><div class="muted small">${Object.entries(p.changes).map(([k, v]) => `${esc(name(k))}: <b>${esc(shownValue(v))}</b>`).join(" · ")}</div></div>
      ${edit ? `<div class="set-control"><button class="btn tiny" type="button" data-toggle="${i}">${p.on ? "Desligar" : "Ligar"}</button><a class="btn tiny" href="#/plan/profiles/${i}">Editar</a><button class="btn tiny" type="button" data-remove="${i}">Remover</button></div>` : ""}</div>`).join("") || (open < 0 ? empty("Nenhum perfil ainda.") : "")}
    ${edit && open < 0 ? `<p><a class="btn primary" href="#/plan/profiles/new">Criar perfil</a></p>` : ""}<div id="p-form"></div>`;
  el.querySelectorAll("[data-toggle]").forEach((b) => b.addEventListener("click", () => save(b, list.map((p, i) => (i === +b.dataset.toggle ? { ...p, on: !p.on } : p)))));
  el.querySelectorAll("[data-remove]").forEach((b) => b.addEventListener("click", () => { if (!b.dataset.sure) { b.dataset.sure = "1"; b.textContent = "Confirmar"; return; } save(b, list.filter((_, i) => i !== +b.dataset.remove)); }));
  if (!edit || open < 0 || open > list.length) return;
  const p = list[open] || { name: "Horário de pico", on: true, from: "18:00", to: "23:00", days: [1, 2, 3, 4, 5, 6, 7], players: 0, changes: { "world.simulation-distance": "5", "world.view-distance": "8" } };
  $("p-form").innerHTML = card(open < list.length ? "Editar perfil" : "Novo perfil", `<div class="form"><label>Nome <input id="p-name" maxlength="40" value="${esc(p.name)}"></label><label>Das <input id="p-from" type="time" value="${esc(p.from)}"></label><label>às <input id="p-to" type="time" value="${esc(p.to)}"></label><label>Só com <input id="p-players" type="number" min="0" max="1000" value="${p.players}"> jogadores ou mais</label></div>
    <div class="days">${DAYS.map((d, i) => `<label><input type="checkbox" value="${i + 1}"${p.days.includes(i + 1) ? " checked" : ""}> ${d}</label>`).join("")}</div><p class="muted small">Se terminar antes de começar (22:00 às 02:00), vale até o dia seguinte. Com limite de jogadores, o perfil continua por 5 minutos depois que eles saem.</p>
    <h3 class="sub">O que muda</h3><div class="settings" id="p-changes"></div><div class="form"><label>Adicionar <select id="p-add"></select></label><button class="btn" type="button" id="p-plus">Adicionar</button></div><div class="row-actions"><button class="btn primary" type="button" id="p-save">Salvar perfil</button><a class="btn" href="#/plan/profiles">Cancelar</a></div>`);
  const changes = { ...p.changes };
  const draw = () => {
    $("p-changes").innerHTML = Object.entries(changes).map(([k, v]) => { const i = items.find((x) => x.key === k); return i ? `<div class="setting" data-key="${esc(k)}"><div><b>${esc(name(k))}</b> <span class="muted small">agora: ${esc(shownValue(i.value))}</span><div class="muted small">${esc(SETTINGS[k][1])}</div></div><div class="set-control">${control({ ...i, value: String(v) }, true)}<button class="btn tiny" type="button" data-drop>Tirar</button></div></div>` : ""; }).join("") || empty("Nada ainda.");
    $("p-add").innerHTML = items.filter((i) => !(i.key in changes)).map((i) => `<option value="${esc(i.key)}">${esc(name(i.key))}</option>`).join("");
    $("p-changes").querySelectorAll(".setting").forEach((box) => { box.querySelector("select, input").addEventListener("input", (e) => { changes[box.dataset.key] = e.target.value; }); box.querySelector("[data-drop]").addEventListener("click", () => { delete changes[box.dataset.key]; draw(); }); });
  };
  draw();
  $("p-plus").addEventListener("click", () => { const i = items.find((x) => x.key === $("p-add").value); if (i) { changes[i.key] = i.value; draw(); } });
  $("p-save").addEventListener("click", (e) => { const next = [...list]; next[open] = { name: $("p-name").value, on: p.on, from: $("p-from").value, to: $("p-to").value, players: Math.max(0, Math.round(+$("p-players").value) || 0), days: [...el.querySelectorAll(".days input:checked")].map((x) => +x.value), changes }; save(e.currentTarget, next); });
}

// ---------------------------------------------------------------- goals
export const goalRow = (g) => { const m = METRICS[g.metric], show = (v) => `${fmt(v, m.digits)}${m.unit ? " " + m.unit : ""}`; return `<div class="goal ${g.ok == null ? "" : g.ok ? "good" : "bad"}"><span aria-hidden="true">${g.ok == null ? "–" : g.ok ? "✓" : "✗"}</span><div><b>${esc(m.name)} ${show(g.target)}</b>${m.hint ? `<div class="muted small">${esc(m.hint)}</div>` : ""}</div><b class="num">${g.value == null ? "sem dados" : show(g.value)}</b></div>`; };
async function renderGoals(el, plans, alive) {
  const [m, e] = await Promise.all([apiText("history/minutes?days=8"), apiText("history/events")]);
  if (!alive()) return;
  const goals = plans.goals, done = checkGoals(goals, parseMinutes(m), parseEvents(e)), hit = done.filter((g) => g.ok).length, known = done.filter((g) => g.ok != null).length, free = Object.entries(METRICS).filter(([id]) => !goals.some((g) => g.metric === id));
  el.innerHTML = `${goals.length ? card(`${hit} de ${known} metas cumpridas`, `<div class="goals">${done.map((g, i) => goalRow(g).replace(/<\/div>$/, `${plans.edit ? `<button class="btn tiny" type="button" data-remove="${i}">Remover</button>` : ""}</div>`)).join("")}</div>`, "últimos 7 dias") : empty("Nenhuma meta ainda. Elas aparecem aqui, no resumo da semana e em cada relatório.")}
    ${plans.edit && free.length ? card("Nova meta", `<div class="form"><label>Meta <select id="g-metric">${free.map(([id, x]) => `<option value="${id}">${esc(x.name)}</option>`).join("")}</select></label><label>Valor <input id="g-target" type="number" step="any" min="0"></label><button class="btn primary" type="button" id="g-add">Criar</button></div>${goals.length ? "" : `<p><button class="btn" type="button" id="g-all">Usar as metas sugeridas</button> <span class="muted small">TPS 19,8, 99% dos ticks abaixo de 40 ms, até 5 minutos de lag por dia e nenhuma queda</span></p>`}`) : ""}
    <p class="muted small">As metas usam o histórico (<code>profiler.history.enabled</code>).</p>`;
  const save = (b, next) => send(b, "plans", { goals: next });
  if ($("g-metric")) {
    const suggest = () => { $("g-target").value = METRICS[$("g-metric").value].suggest; };
    suggest(); $("g-metric").addEventListener("change", suggest);
    $("g-add").addEventListener("click", (ev) => { if ($("g-target").value !== "") save(ev.currentTarget, [...goals, { metric: $("g-metric").value, target: +$("g-target").value }]); });
    $("g-all")?.addEventListener("click", (ev) => save(ev.currentTarget, ["tps", "p99", "lag", "crashes"].map((metric) => ({ metric, target: METRICS[metric].suggest }))));
  }
  el.querySelectorAll("[data-remove]").forEach((b) => b.addEventListener("click", () => save(b, goals.filter((x) => x.metric !== done[+b.dataset.remove].metric))));
}

// ---------------------------------------------------------------- capacity
async function renderCapacity(el, plans, alive) {
  el.innerHTML = `<p class="muted">Calculando…</p>`;
  const [text, events, { reports }] = await Promise.all([apiText("history/minutes?days=30"), apiText("history/events"), api("reports")]);
  const minutes = parseMinutes(text), cuts = parseEvents(events).filter((e) => e.kind === "start").map((e) => e.t), calm = minutes.filter((m) => !cuts.some((c) => m.t >= c - 60000 && m.t < c + 5 * 60000)); // starting up is not the usual load
  let fit = capacity(calm), from = "history", note = "";
  if (!fit) {
    // one recording: the cost around the players, shared among them; the rest is fixed
    for (const x of reports.filter((v) => !isAuto(v.id) && !isMemory(v.id)).slice(0, 5)) {
      const r = await report(x.id).catch(() => null);
      if (!alive()) return;
      const players = r ? avg(column(r, "players")) : 0;
      if (!r?.timings?.sampledTicks || players < 1) continue;
      const mspt = r.ticks.avg / 1000, around = sum(playerCosts(r).players.map((p) => p.shared)), slope = Math.min(around, mspt) / players;
      fit = { mspt: { base: mspt - slope * players, slope, error: slope * 0.5, r2: 0 }, busy: Math.max(1, r.ticks.percentiles.p95 / 1000 / Math.max(0.1, mspt)), seen: Math.round(players), points: [{ players: Math.round(players), mspt, minutes: 1 }] };
      from = "report"; note = `gravação de ${idDate(x.id).toLocaleString("pt-BR")}, com ${fmt(players, 0)} ${players < 1.5 ? "jogador" : "jogadores"}`;
      break;
    }
  }
  if (!alive()) return;
  if (!fit) { el.innerHTML = empty("Ainda não há dados. Deixe o histórico ligado enquanto o número de jogadores muda, ou faça uma gravação com pelo menos um jogador."); return; }
  const { base, slope, error } = fit.mspt, safe = playersAt(base, slope, 50, fit.busy), low = playersAt(base, slope + 2 * error, 50, fit.busy), high = playersAt(base, Math.max(slope - 2 * error, slope / 4), 50, fit.busy), show = (v) => (v > 2000 ? "mais de 2.000" : fmt(v, 0)), flat = slope <= 0 || fit.mspt.r2 < 0.1, far = safe > fit.seen * 3, weak = from === "report" || flat;
  const max = Math.max(10, Math.min(1000, Math.ceil(Math.max(fit.seen * 2, Math.min(safe, 900) * 1.3) / 10) * 10));
  el.innerHTML = `<div class="grid g4">${stat("Sem ninguém", fmt(Math.max(0, base), 1) + " ms", "custo fixo do tick")}${stat("Cada jogador", slope > 0 ? `+${fmt(slope, 2)} ms` : "–", from === "history" ? `medido com até ${fit.seen} jogadores` : "estimado")}${stat("Cabem com folga", flat && from === "history" ? "?" : show(safe), flat && from === "history" ? "os jogadores quase não mudam o tick" : `entre ${show(low)} e ${show(high)}`)}${stat("Horas ruins", `${fmt(fit.busy, 1)}×`, "quanto os piores 5% pesam a mais")}</div>
    <div class="finding ${weak || far ? "warn" : "info"}"><span class="dot" aria-hidden="true">${weak || far ? "!" : "i"}</span><div><div class="ftitle">${from === "report" ? "Estimativa fraca, de uma gravação só" : flat ? "Os dados ainda não mostram quanto um jogador pesa" : far ? `Muito além do que já foi visto (${fit.seen} jogadores)` : "Baseado no histórico do servidor"}</div><div class="muted">${from === "report" ? `Usa a ${esc(note)}. Supõe que cada jogador novo traria o mesmo em volta.` : `${fmt(calm.length, 0)} minutos, com ${fit.points.length} quantidades de jogadores diferentes.`} Jogadores juntos pesam menos; explorando ou com farms, mais. Rede e memória não entram na conta.</div></div></div>
    ${card("Simulador", `<label class="sim"><span>Com <b id="c-n"></b> jogadores</span><input type="range" id="c-range" min="0" max="${max}" value="${Math.min(max, Math.max(1, fit.seen))}"></label><div class="grid g4" id="c-out"></div><div class="sim-what"><label>E se cada jogador pesasse <select id="c-per"><option value="1">o mesmo</option><option value="0.75">25% menos</option><option value="0.5">metade</option><option value="1.5">50% mais</option></select></label><label>e o custo fixo caísse <select id="c-fix"><option value="1">nada</option><option value="0.75">25%</option><option value="0.5">50%</option></select></label></div><div id="c-line"></div>`, "arraste para simular")}`;
  const measured = (v) => { const i = fit.points.findIndex((p) => p.players >= v), b = fit.points[i], a = fit.points[i - 1]; return i < 0 || (!a && b.players !== v) ? null : !a ? b.mspt : a.mspt + ((b.mspt - a.mspt) * (v - a.players)) / (b.players - a.players); };
  const draw = () => {
    const n = +$("c-range").value, s = Math.max(0, slope) * +$("c-per").value, b = Math.max(0, base) * +$("c-fix").value, usual = b + s * n, worst = usual * fit.busy, tps = (v) => Math.min(20, 1000 / Math.max(50, v));
    $("c-n").textContent = fmt(n, 0);
    $("c-out").innerHTML = stat("Tick normal", fmt(usual, 1) + " ms", `TPS ${fmt(tps(usual), 1)}`, level(usual, 30, 50)) + stat("Nas horas ruins", fmt(worst, 1) + " ms", `TPS ${fmt(tps(worst), 1)}`, level(worst, 35, 50)) + stat("Folga", pct(Math.max(0, 1 - worst / 50), 0), "do limite de 50 ms", level(worst, 35, 50)) + stat("Cabem com folga", show(playersAt(b, s, 50, fit.busy)), "nesta simulação");
    const x = Array.from({ length: 61 }, (_, i) => (i * max) / 60);
    line($("c-line"), x, [{ name: "normal", values: x.map((v) => b + s * v), color: css("--c4") }, { name: "horas ruins", values: x.map((v) => (b + s * v) * fit.busy), color: css("--c2") }, ...(fit.points.length > 1 ? [{ name: "medido", values: x.map(measured), color: css("--c3") }] : [])], { unit: " ms", threshold: 50, height: 230, xfmt: (v) => `${fmt(v, 0)} jogadores`, marks: [{ x: n, label: "simulado", color: css("--local-ink") }] });
  };
  for (const id of ["c-range", "c-per", "c-fix"]) $(id).addEventListener("input", draw);
  draw();
}
