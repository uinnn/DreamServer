// Settings the page can change (profiler.web.edit): explanations, the apply/undo buttons and the settings page.
import { esc, card, pill, empty } from "./util.js";
import { api, post } from "./net.js";

/** key -> [name, what it does, the catch] */
export const SETTINGS = {
  "ai.dab.enabled": ["IA mais leve longe dos jogadores", "Mobs distantes pensam com menos frequência (DAB).", "Mobs longe reagem um pouco mais devagar."],
  "ai.dab.start-distance": ["Distância em que a IA começa a ficar mais leve", "Em blocos. Menor = mais economia.", "Muito baixo deixa mobs próximos lentos."],
  "ai.dab.max-tick-interval": ["Intervalo máximo da IA distante", "De quantos em quantos ticks os mobs mais distantes pensam.", "Alto demais deixa farms distantes mais lentas."],
  "world.simulation-distance": ["Distância de simulação", "Até quantos chunks do jogador mobs, farms e redstone funcionam.", "Farms mais longe que isso param."],
  "world.view-distance": ["Distância de visão", "Quantos chunks cada jogador recebe.", "Os jogadores enxergam menos longe."],
  "entities.limits.items-per-chunk": ["Limite de itens no chão por chunk", "Itens além do limite são descartados. -1 = sem limite.", "Itens acima do limite somem."],
  "entities.limits.xp-orbs-per-chunk": ["Limite de orbes de XP por chunk", "-1 = sem limite.", "XP acima do limite some."],
  "entities.limits.mobs-per-chunk": ["Limite de mobs por chunk", "Vale para spawn natural, spawners, ovos e reprodução. -1 = sem limite.", "Farms grandes rendem menos."],
  "world.spawn-limits.monsters": ["Limite de monstros por jogador", "-1 = padrão do servidor.", "Menos monstros no mundo."],
  "world.spawn-limits.animals": ["Limite de animais por jogador", "-1 = padrão do servidor.", "Menos animais novos."],
  "world.spawn-limits.water-animals": ["Limite de animais aquáticos", "-1 = padrão do servidor.", "Menos lulas e golfinhos."],
  "world.spawn-limits.water-ambient": ["Limite de peixes", "-1 = padrão do servidor.", "Menos peixes."],
  "world.spawn-limits.ambient": ["Limite de morcegos", "-1 = padrão do servidor.", "Menos morcegos."],
  "world.ticks-per-spawn.monsters": ["Intervalo entre tentativas de spawn de monstros", "Em ticks. -1 = padrão.", "Monstros aparecem mais devagar."],
  "entities.push": ["Entidades se empurram", "Desligar tira o custo de mobs amontoados se empurrando.", "Farms que usam empurrão ou morte por aperto param."],
  "entities.ai.villagers": ["IA dos aldeões", "Desligar tira todo o custo de pensar dos aldeões.", "Aldeões ficam parados e não repõem trocas."],
  "block-entities.hoppers": ["Funis funcionam", "Desligar para todos os funis.", "Nenhum funil move itens."],
  "block-entities.furnaces": ["Fornalhas funcionam", "Desligar para todas as fornalhas.", "Nada é fundido."],
  "block-entities.spawners": ["Spawners funcionam", "Desligar para todos os spawners.", "Farms de spawner param."],
  "paper-world.collisions.max-entity-collisions": ["Colisões por entidade", "Com quantas outras cada entidade se empurra por tick (padrão 8).", "Amontoados se espalham mais devagar."],
  "paper-world.misc.redstone-implementation": ["Algoritmo da redstone", "ALTERNATE_CURRENT faz o mesmo trabalho com muito menos atualizações.", "Circuitos que dependem da ordem exata das atualizações podem mudar."],
  "paper-world.misc.update-pathfinding-on-block-update": ["Recalcular caminhos quando um bloco muda", "Desligar evita que mobs refaçam o caminho a cada bloco alterado.", "Mobs demoram mais para notar portas e blocos novos."],
  "paper-world.hopper.cooldown-when-full": ["Funil espera quando o destino está cheio", "Evita que funis cheios tentem a cada tick.", ""],
  "paper-world.hopper.disable-move-event": ["Funis não avisam os plugins", "Desliga o evento InventoryMoveItemEvent, que roda a cada item movido.", "Plugins de proteção ou de loja que dependem dele deixam de ver os funis."],
  "paper-world.hopper.ignore-occluding-blocks": ["Funil ignora blocos sólidos acima", "Funis não procuram carrinhos e baús dentro de blocos sólidos.", "Carrinhos com baú dentro de blocos não são esvaziados."],
  "paper-world.entities.armor-stands.tick": ["Suportes de armadura rodam ticks", "Desligar tira o custo de suportes decorativos.", "Eles não caem nem são empurrados pela água."],
  "paper-world.entities.armor-stands.do-collision-entity-lookups": ["Suportes de armadura procuram colisões", "Desligar evita buscas por entidades próximas.", "Carrinhos não empurram suportes de armadura."],
  "paper-world.environment.optimize-explosions": ["Explosões otimizadas", "Reaproveita cálculos quando muitas explosões acontecem juntas.", "O dano pode mudar um pouco em explosões simultâneas."],
  "paper-world.tick-rates.mob-spawner": ["Intervalo dos spawners", "De quantos em quantos ticks cada spawner roda (padrão 1).", "Spawners ficam mais lentos."],
  "paper-world.tick-rates.grass-spread": ["Intervalo da grama", "De quantos em quantos ticks a grama tenta se espalhar.", "A grama se espalha mais devagar."],
  "paper-world.tick-rates.container-update": ["Intervalo de atualização de inventários abertos", "De quantos em quantos ticks o inventário aberto é reenviado.", "Mudanças aparecem com pequeno atraso."],
  "paper-world.chunks.max-auto-save-chunks-per-tick": ["Chunks salvos por tick", "Quantos chunks o salvamento automático grava em cada tick (padrão 24).", "O salvamento demora mais para terminar."],
};

let state = null;
/** Current values from the server; null when it does not answer. Asked once and after every change. */
export async function tuning(fresh = false) {
  if (!state || fresh) { try { state = await api("tuning"); } catch { state = null; } }
  return state;
}
export const settingItem = (key) => item(key);
export const shownValue = (v) => show(String(v));
const item = (key) => state?.items.find((i) => i.key === key);
const effective = (i) => (i.value === "-1" && i.key === "world.simulation-distance" ? `${state.serverSimulationDistance} (em uso)` : i.value === "-1" && i.key === "world.view-distance" ? `${state.serverViewDistance} (em uso)` : i.value);
// numbers that cost less when lower / higher: a suggestion the server already beats is not shown
const LOWER = new Set(["world.simulation-distance", "world.view-distance", "paper-world.collisions.max-entity-collisions", "paper-world.chunks.max-auto-save-chunks-per-tick"]);
const HIGHER = new Set(["world.ticks-per-spawn.monsters", "paper-world.tick-rates.mob-spawner"]);
const beaten = (i, value) => { const now = parseInt(effective(i), 10); return now >= 0 && ((LOWER.has(i.key) && now < value) || (HIGHER.has(i.key) && now > value)); };
const show = (v) => (v === "true" ? "ligado" : v === "false" ? "desligado" : v);

/** Buttons for the changes a finding suggests; leaves out what is already set. */
export function suggestions(list) {
  if (!state || !list?.length) return "";
  return list.map(([key, value]) => {
    const i = item(key);
    if (!i || beaten(i, value)) return "";
    if (String(i.value).toLowerCase() === String(value).toLowerCase()) return `<div class="tune done">${pill("já aplicado", "good")} ${esc(SETTINGS[key][0])}: <b>${esc(show(i.value))}</b></div>`;
    return `<div class="tune" data-key="${esc(key)}" data-value="${esc(value)}"><div><b>${esc(SETTINGS[key][0])}</b>: ${esc(show(effective(i)))} → <b>${esc(show(String(value)))}</b>
      <div class="muted small">${esc(SETTINGS[key][1])}${SETTINGS[key][2] ? ` <span class="catch">Cuidado: ${esc(SETTINGS[key][2])}</span>` : ""}</div></div>
      ${state.edit ? `<span class="set-control"><a class="btn" href="#/plan/tests/${encodeURIComponent(key)}/${encodeURIComponent(value)}" title="Medir antes e depois, sem deixar mudado">Testar</a><button class="btn primary" type="button" data-apply>Aplicar</button></span>` : `<button class="btn tiny" type="button" data-copy="${esc(`/dream template set ${key} ${value}`)}">copiar comando</button>`}</div>`;
  }).join("");
}

/** Apply buttons inside el: the second click confirms. after() runs when something changed. */
export function bindSuggestions(el, after) {
  el.querySelectorAll("[data-apply]").forEach((b) => b.addEventListener("click", async () => {
    const box = b.closest(".tune");
    if (!b.dataset.sure) {
      b.dataset.sure = "1"; b.textContent = "Confirmar";
      setTimeout(() => { if (b.isConnected && !b.disabled) { delete b.dataset.sure; b.textContent = "Aplicar"; } }, 5000);
      return;
    }
    b.disabled = true; b.textContent = "Aplicando…";
    try {
      const change = await post("control/set", { key: box.dataset.key, value: box.dataset.value });
      await tuning(true);
      box.innerHTML = `<div>${pill("aplicado", "good")} <b>${esc(SETTINGS[box.dataset.key][0])}</b>: ${esc(show(change.from))} → <b>${esc(show(change.to))}</b><div class="muted small">Já está valendo. Grave outro relatório e compare para ver o efeito.</div></div><button class="btn" type="button">Desfazer</button>`;
      box.querySelector("button").addEventListener("click", (e) => undo(change.id, e.currentTarget, box, after));
    } catch (e) { b.disabled = false; delete b.dataset.sure; b.textContent = "Aplicar"; fail(box, e); }
  }));
}
function fail(box, e) {
  box.querySelector(".tune-error")?.remove();
  box.insertAdjacentHTML("beforeend", `<div class="tune-error">${esc(e.message)}</div>`);
}
async function undo(id, button, box, after) {
  button.disabled = true;
  try { const c = await post("control/undo", { id }); await tuning(true); box.innerHTML = `<div>${pill("desfeito")} ${esc(SETTINGS[c.key]?.[0] || c.key)} voltou para <b>${esc(show(item(c.key)?.value ?? c.from))}</b></div>`; after?.(); } catch (e) { button.disabled = false; fail(box, e); }
}

// ---------------------------------------------------------------- settings page
const GROUPS = [["IA e entidades", /^(ai|entities)\./], ["Distâncias e spawn", /^world\./], ["Blocos", /^block-entities\./], ["Paper", /^paper-world\./]];
/** Field to choose the value of a setting. */
export const control = (i, edit) => i.type === "bool"
  ? `<select aria-label="${esc(SETTINGS[i.key][0])}" ${edit ? "" : "disabled"}><option value="true"${i.value === "true" ? " selected" : ""}>ligado</option><option value="false"${i.value === "false" ? " selected" : ""}>desligado</option></select>`
  : i.type === "choice" ? `<select aria-label="${esc(SETTINGS[i.key][0])}" ${edit ? "" : "disabled"}>${i.options.map((o) => `<option${o === i.value ? " selected" : ""}>${esc(o)}</option>`).join("")}</select>`
  : `<input type="number" aria-label="${esc(SETTINGS[i.key][0])}" min="${i.min}" max="${i.max}" value="${esc(i.value)}" ${edit ? "" : "disabled"}>`;
export async function renderTuning($app, alive) {
  await tuning(true);
  if (!alive()) return;
  const head = `<div class="report-head"><div><div class="muted small">Ajustes</div><div class="rtitle">Configurações de desempenho</div></div></div>`;
  if (!state) { $app.innerHTML = head + `<div class="card error">O servidor não respondeu. Tente de novo em alguns segundos.</div>`; return; }
  const items = state.items.filter((i) => SETTINGS[i.key]);
  $app.innerHTML = head + `
    ${state.edit ? `<p class="muted">As mudanças vão para <code>overrides</code> no dream.yml, valem na hora e podem ser desfeitas.</p>` : `<div class="finding info"><span class="dot" aria-hidden="true">i</span><div><div class="ftitle">Somente leitura</div><div class="muted">Para mudar por aqui, ligue <code>profiler.web.edit: true</code> no dream.yml e rode <code>/dream template reload</code>. Quem tiver o link poderá mudar estas configurações.</div></div></div>`}
    ${GROUPS.map(([name, match]) => `<section class="block"><h1>${name}</h1><div class="card settings">${items.filter((i) => match.test(i.key)).map((i) => `<div class="setting" data-key="${esc(i.key)}">
      <div><b>${esc(SETTINGS[i.key][0])}</b> ${i.overridden ? pill("mudado no dream.yml", "good") : ""} ${i.players ? pill("muda o jogo", "warn") : ""} ${i.temporary ? pill("controlado por um perfil ou teste", "info") : ""}
        <div class="muted small">${esc(SETTINGS[i.key][1])}${SETTINGS[i.key][2] ? ` <span class="catch">Cuidado: ${esc(SETTINGS[i.key][2])}</span>` : ""}</div><div class="mono muted small">${esc(i.key)}</div></div>
      <div class="set-control">${control(i, state.edit && !i.temporary)}${state.edit && !i.temporary ? `<button class="btn" type="button" data-save disabled>Salvar</button>${i.overridden ? `<button class="btn ghost" type="button" data-reset title="Voltar ao valor do template">Padrão</button>` : ""}` : ""}</div></div>`).join("") || empty("Nada neste grupo.")}</div></section>`).join("")}
    <section class="block"><h1>Mudanças feitas por aqui</h1>${card("Últimas mudanças", state.changes.length ? `<div class="settings">${[...state.changes].reverse().slice(0, 40).map((c) => `<div class="setting"><div><b>${esc(SETTINGS[c.key]?.[0] || c.key)}</b>: ${esc(show(c.from))} → ${esc(show(c.to))}<div class="muted small">${new Date(c.t).toLocaleString("pt-BR")}${c.undone ? " · desfeita" : ""}</div></div>
      ${state.edit && !c.undone ? `<button class="btn" type="button" data-undo="${esc(c.id)}">Desfazer</button>` : ""}</div>`).join("")}</div>` : empty("Nenhuma mudança ainda."))}</section>`;
  const again = () => renderTuning($app, alive);
  $app.querySelectorAll(".setting[data-key]").forEach((box) => {
    const field = box.querySelector("select, input"), save = box.querySelector("[data-save]"), before = field.value;
    field.addEventListener("input", () => { if (save) save.disabled = field.value === before || field.value === ""; });
    const send = async (button, value) => { button.disabled = true; try { await post("control/set", { key: box.dataset.key, value }); again(); } catch (e) { button.disabled = false; fail(box, e); } };
    save?.addEventListener("click", () => send(save, field.value));
    box.querySelector("[data-reset]")?.addEventListener("click", (e) => send(e.currentTarget, null));
  });
  $app.querySelectorAll("[data-undo]").forEach((b) => b.addEventListener("click", async () => { b.disabled = true; try { await post("control/undo", { id: b.dataset.undo }); again(); } catch (e) { b.disabled = false; fail(b.closest(".setting"), e); } }));
}
