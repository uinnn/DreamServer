// Events tab: search any event, and one page per event with everything known about it.
import { esc, fmt, pct, sum, ms, ns, css, level, simple, splitFrame, card, stat, pill, empty, table } from "./util.js";
import { bars, color } from "./charts.js";
import { openBars } from "./bars.js";
import { ownerOfName } from "./stacks.js";
import { suggestions, bindSuggestions } from "./tuning.js";

const $ = (id) => document.getElementById(id);
const ORDER = ["LOWEST", "LOW", "NORMAL", "HIGH", "HIGHEST", "MONITOR"];

/** Event -> [in Portuguese, when it fires, tip about its cost, settings that help]. */
const KNOWN = {
  PlayerMoveEvent: ["Jogador se move", "Cada vez que um jogador anda ou vira a câmera, até 20 vezes por segundo para cada um.", "O código deve sair logo no começo quando o jogador não mudou de bloco (event.hasChangedBlock())."],
  BlockPlaceEvent: ["Jogador coloca um bloco", "Cada bloco colocado por um jogador."], BlockBreakEvent: ["Jogador quebra um bloco", "Cada bloco quebrado por um jogador."],
  BlockPhysicsEvent: ["Bloco recebe atualização de um vizinho", "A cada vizinho que muda: redstone, água, areia, pistões. Pode passar de milhares por tick.", "É um dos eventos mais frequentes que existem. Qualquer trabalho aqui pesa muito."],
  BlockRedstoneEvent: ["Sinal de redstone muda", "Cada mudança de força de um fio, tocha, repetidor ou lâmpada."], BlockFromToEvent: ["Água ou lava escorre", "Cada bloco para onde o líquido se espalha."], BlockGrowEvent: ["Planta cresce", "Cada etapa de crescimento."], BlockSpreadEvent: ["Bloco se espalha", "Grama, cogumelo, fogo, trepadeira."], BlockFormEvent: ["Bloco se forma", "Neve, gelo, obsidiana, concreto."], BlockFadeEvent: ["Bloco desaparece aos poucos", "Gelo e neve derretendo, coral morrendo."], LeavesDecayEvent: ["Folhas caem", "Cada folha que some sozinha."], BlockDispenseEvent: ["Ejetor ou liberador age", "Cada item lançado."], BlockPistonExtendEvent: ["Pistão empurra", "Cada vez que um pistão estica."], BlockPistonRetractEvent: ["Pistão puxa", "Cada vez que um pistão recolhe."], BlockExplodeEvent: ["Bloco explode", "Camas, âncoras e explosões de plugins."], BlockDamageEvent: ["Jogador começa a quebrar um bloco", "No primeiro golpe."], SignChangeEvent: ["Placa é escrita", "Quando o jogador termina de editar."],
  PlayerInteractEvent: ["Jogador clica", "Clique esquerdo ou direito no ar ou em um bloco; costuma disparar uma vez para cada mão."], PlayerInteractEntityEvent: ["Jogador clica numa entidade", "Clique direito em mob, quadro ou aldeão."], PlayerInteractAtEntityEvent: ["Jogador clica num ponto da entidade", "Como o anterior, com a posição exata."], PlayerJoinEvent: ["Jogador entra", "Uma vez por entrada.", "Consultas a banco de dados aqui travam o servidor: devem ser assíncronas."], PlayerQuitEvent: ["Jogador sai", "Uma vez por saída."], PlayerLoginEvent: ["Jogador tenta entrar", "Antes de entrar no mundo."], AsyncPlayerPreLoginEvent: ["Conexão sendo verificada", "Fora da thread principal: é o lugar certo para banco de dados."], AsyncChatEvent: ["Jogador fala no chat", "Cada mensagem, fora da thread principal."], AsyncPlayerChatEvent: ["Jogador fala no chat (antigo)", "Cada mensagem, fora da thread principal."], PlayerCommandPreprocessEvent: ["Jogador usa um comando", "Cada comando, antes de rodar."], PlayerCommandSendEvent: ["Lista de comandos enviada", "Ao entrar e quando as permissões mudam."], PlayerTeleportEvent: ["Jogador se teleporta", "Comandos, pérolas, portais e plugins."], PlayerRespawnEvent: ["Jogador renasce", "Depois de morrer."], PlayerDropItemEvent: ["Jogador solta um item", "Cada item solto."], PlayerItemHeldEvent: ["Jogador troca o item da mão", "Cada giro da roda do mouse."], PlayerToggleSneakEvent: ["Jogador agacha ou levanta", "Cada vez."], PlayerSwapHandItemsEvent: ["Jogador troca as mãos", "Tecla F."], PlayerBucketEmptyEvent: ["Jogador esvazia um balde", "Cada uso."], PlayerFishEvent: ["Jogador pesca", "Cada etapa da pescaria."], PlayerItemConsumeEvent: ["Jogador come ou bebe", "Ao terminar."], PlayerChangedWorldEvent: ["Jogador muda de mundo", "Depois de trocar."],
  InventoryClickEvent: ["Clique num inventário", "Cada clique em baú, menu ou mochila."], InventoryOpenEvent: ["Inventário abre", "Cada abertura."], InventoryCloseEvent: ["Inventário fecha", "Cada fechamento."], InventoryDragEvent: ["Item arrastado no inventário", "Ao distribuir itens arrastando."], InventoryMoveItemEvent: ["Funil move um item", "Cada item que um funil, liberador ou carrinho move.", "Com muitos funis dispara sem parar. Se nenhum plugin precisa dele, dá para desligar.", [["paper-world.hopper.disable-move-event", true], ["paper-world.hopper.cooldown-when-full", true]]], InventoryPickupItemEvent: ["Funil recolhe um item do chão", "Cada item recolhido."], PrepareItemCraftEvent: ["Mesa de trabalho calcula a receita", "A cada item colocado na grade."], CraftItemEvent: ["Item é fabricado", "Cada fabricação."], FurnaceSmeltEvent: ["Fornalha termina um item", "Cada item pronto."], FurnaceBurnEvent: ["Fornalha queima combustível", "Cada combustível."],
  CreatureSpawnEvent: ["Mob nasce", "Spawn natural, spawner, ovo, comando ou reprodução.", "Se um plugin cancela quase todos, o servidor sorteia e cria mobs à toa: é melhor baixar o limite de spawn.", [["world.ticks-per-spawn.monsters", 4]]], PreCreatureSpawnEvent: ["Mob vai nascer", "Antes de criar o mob; cancelar aqui é mais barato."], PreSpawnerSpawnEvent: ["Spawner vai criar um mob", "Antes de criar."], SpawnerSpawnEvent: ["Spawner cria um mob", "Cada mob."], EntitySpawnEvent: ["Entidade aparece", "Mobs, itens, flechas, carrinhos."], ItemSpawnEvent: ["Item aparece no chão", "Cada item solto."], ItemMergeEvent: ["Itens no chão se juntam", "Cada junção."], ItemDespawnEvent: ["Item some", "Depois de 5 minutos no chão."], EntityAddToWorldEvent: ["Entidade entra no mundo", "Ao nascer e ao carregar o chunk."], EntityRemoveFromWorldEvent: ["Entidade sai do mundo", "Ao morrer, sumir ou descarregar."], EntityRemoveEvent: ["Entidade removida", "Morte, sumiço ou chunk descarregado."], EntityDamageEvent: ["Entidade leva dano", "Queda, fogo, afogamento, golpes."], EntityDamageByEntityEvent: ["Entidade fere outra", "Golpes, flechas, explosões."], EntityDeathEvent: ["Entidade morre", "Cada morte."], PlayerDeathEvent: ["Jogador morre", "Cada morte."], EntityTargetEvent: ["Mob escolhe um alvo", "Cada troca de alvo."], EntityTargetLivingEntityEvent: ["Mob escolhe um alvo vivo", "Cada troca de alvo."], EntityMoveEvent: ["Mob se move", "Cada passo de cada mob.", "Só dispara se algum plugin escuta, e aí custa para todos os mobs do servidor. Evite plugins que usam isto."], EntityPathfindEvent: ["Mob calcula um caminho", "Cada busca de caminho."], EntityExplodeEvent: ["Entidade explode", "Creepers e TNT."], ExplosionPrimeEvent: ["Explosão vai acontecer", "Antes do estrago."], EntityPickupItemEvent: ["Entidade pega um item", "Jogador ou mob."], EntityChangeBlockEvent: ["Entidade muda um bloco", "Enderman, ovelha comendo grama, areia caindo."], EntityInteractEvent: ["Mob pisa em algo", "Placas de pressão e plantações."], EntityTeleportEvent: ["Entidade se teleporta", "Enderman, lobo, shulker."], EntityRegainHealthEvent: ["Entidade recupera vida", "Cada cura."], FoodLevelChangeEvent: ["Fome muda", "Cada ponto de fome."], ProjectileLaunchEvent: ["Projétil é lançado", "Flechas, neve, poções."], ProjectileHitEvent: ["Projétil acerta", "Cada impacto."], EntityKnockbackEvent: ["Entidade é empurrada por um golpe", "Cada empurrão."], VehicleMoveEvent: ["Veículo se move", "Barcos e carrinhos, até 20 vezes por segundo cada."], VehicleUpdateEvent: ["Veículo roda um tick", "20 vezes por segundo para cada barco e carrinho."],
  ChunkLoadEvent: ["Chunk carrega", "Cada chunk que entra na memória.", "Varrer os blocos do chunk aqui causa picos quando alguém voa ou se teleporta."], ChunkUnloadEvent: ["Chunk descarrega", "Cada chunk que sai da memória."], EntitiesLoadEvent: ["Entidades de um chunk carregam", "Pouco depois do chunk."], EntitiesUnloadEvent: ["Entidades de um chunk descarregam", "Ao soltar o chunk."], ChunkPopulateEvent: ["Chunk novo fica pronto", "Só em terreno gerado agora."], PlayerChunkLoadEvent: ["Chunk é enviado a um jogador", "Cada chunk para cada jogador."], PlayerChunkUnloadEvent: ["Chunk deixa de ser visto", "Cada chunk para cada jogador."], WorldSaveEvent: ["Mundo é salvo", "No salvamento automático."], StructureGrowEvent: ["Árvore cresce", "Mudas e cogumelos gigantes."],
  ServerTickStartEvent: ["Tick começa", "20 vezes por segundo."], ServerTickEndEvent: ["Tick termina", "20 vezes por segundo."], GenericGameEvent: ["Vibração para o sculk", "Passos, blocos, itens: tudo que um sensor de sculk ouviria.", "Dispara para quase toda ação do jogo."], PlayerTrackEntityEvent: ["Jogador começa a ver uma entidade", "Cada entidade que aparece para cada jogador."], PlayerUntrackEntityEvent: ["Jogador deixa de ver uma entidade", "Cada entidade que some para cada jogador."], ServerListPingEvent: ["Servidor aparece na lista de alguém", "Cada atualização da lista."], PaperServerListPingEvent: ["Servidor aparece na lista de alguém", "Cada atualização da lista."], TabCompleteEvent: ["Sugestão de comando (Tab)", "Cada pedido de sugestão."], AsyncTabCompleteEvent: ["Sugestão de comando (Tab)", "Cada letra digitada num comando, fora da thread principal."], PluginEnableEvent: ["Plugin liga", "Ao iniciar."], CampfireStartEvent: ["Fogueira começa a assar", "Cada item."], BeaconEffectEvent: ["Farol dá um efeito", "Cada jogador perto, a cada 4 segundos."], PlayerStatisticIncrementEvent: ["Estatística do jogador sobe", "Passos, pulos, blocos quebrados: muito frequente."], PlayerInputEvent: ["Tecla de movimento muda", "Cada tecla apertada ou solta."], PlayerArmSwingEvent: ["Jogador balança o braço", "Cada clique."], PlayerAnimationEvent: ["Jogador balança o braço", "Cada clique."],
};
export const eventName = (name) => KNOWN[name]?.[0] || "";

/**
 * Everything about events, joined: what fired, who listened and who is registered. Reports of older versions only have
 * the listeners: fires, callers and registrations are null there.
 */
export function eventsOf(r) {
  if (r.eventList) return r.eventList;
  const t = r.timings, map = new Map(), seconds = r.meta.durationMs / 1000, n = Math.max(1, t.sampledTicks), rate = r.ticks.count / n; // only some ticks are measured
  const get = (name, async) => { const key = name + (async ? "#" : ""); if (!map.has(key)) map.set(key, { name, key, async, type: "", nanos: 0, calls: null, max: 0, cancelled: 0, callers: null, seen: 0, listeners: [], plugins: [] }); return map.get(key); };
  for (const [name, type, async, nanos, calls, max, cancelled, seen, callers] of t.events || []) {
    const e = get(name, async);
    Object.assign(e, { type, nanos: e.nanos + nanos, calls: (e.calls || 0) + calls, max: Math.max(e.max, max), cancelled: e.cancelled + cancelled, seen: e.seen + seen, callers: [...(e.callers || []), ...callers] });
  }
  for (const [list, async] of [[t.listeners, false], [t.asyncListeners || [], true]]) for (const l of list) {
    const e = get(l[1], async);
    e.listeners.push({ plugin: l[0], type: l[2], priority: l[3], nanos: l[4], calls: l[5], max: l[6], cancels: l[7] ?? null, uncancels: l[8] ?? 0 });
  }
  for (const e of map.values()) {
    e.cost = sum(e.listeners.map((l) => l.nanos)); // the listeners only: that is what plugins can change
    const by = new Map();
    for (const l of e.listeners) by.set(l.plugin, (by.get(l.plugin) || 0) + l.nanos);
    e.plugins = [...by].sort((a, b) => b[1] - a[1]);
    e.perTick = e.async ? 0 : e.cost / 1e6 / n;
    e.perSecond = e.calls == null ? null : (e.calls * (e.async ? 1 : rate)) / Math.max(1, seconds);
    e.custom = e.type && !/^(org\.bukkit\.|io\.papermc\.|com\.destroystokyo\.paper\.|org\.spigotmc\.)/.test(e.type);
  }
  return (r.eventList = [...map.values()].sort((a, b) => b.cost - a.cost));
}
/** Handlers registered for an event, also the ones that never ran. null when the report does not have them. */
function registered(r, name) {
  if (!r.plugins.some((p) => p.handlers)) return null;
  return r.plugins.flatMap((p) => (p.handlers || []).filter((h) => h[0] === name).map(([, type, method, priority, ignore]) => ({ plugin: p.name, type, method, priority, ignore })));
}
const plain = (s) => s.toLowerCase().normalize("NFD").replace(/[\u0300-\u036f]/g, "");
/** "block place", "BlockPlaceEvent", "colocar bloco" or a plugin name: every word must match something. */
export function matchEvents(list, text) {
  const words = plain(text).split(/[^a-z0-9]+/).filter(Boolean).map((w) => (w.length > 5 ? w.replace(/(ar|er|ir|a|e|o|s)$/, "") : w));
  if (!words.length) return list;
  return list.filter((e) => { const hay = plain(`${e.name} ${eventName(e.name)} ${(KNOWN[e.name]?.[1]) || ""} ${e.plugins.map((p) => p[0]).join(" ")}`); return words.every((w) => hay.includes(w)); });
}
/** Who fires an event: { label, sub, plugin, value (0..1) }. */
export function callersOf(e) {
  const by = new Map(), all = sum((e.callers || []).map((c) => c[2])) || 1;
  for (const [source, plugin, count] of e.callers || []) { const key = source + "\t" + plugin; const v = by.get(key) || { source, plugin, value: 0 }; v.value += count / all; by.set(key, v); }
  return [...by.values()].sort((a, b) => b.value - a.value);
}

// ---------------------------------------------------------------- pages
export function renderEvents(el, r, o) {
  if (!r.timings?.sampledTicks) { el.innerHTML = empty("Este relatório não tem medição exata dos eventos. Grave com <code>/dream profiler start</code>."); return; }
  const list = eventsOf(r);
  if (o.item) { const want = decodeURIComponent(o.item); renderEvent(el, r, list.find((e) => e.key === want) || list.find((e) => e.name === want), want); return; }
  const main = list.filter((e) => !e.async), cost = sum(main.map((e) => e.perTick)), mspt = Math.max(0.001, r.ticks.avg / 1000), fires = sum(main.map((e) => e.perSecond || 0)), known = list.some((e) => e.calls != null);
  const wasted = main.filter((e) => e.calls > 50 && e.cancelled / e.calls > 0.9)[0], often = [...main].sort((a, b) => (b.perSecond || 0) - (a.perSecond || 0))[0];
  el.innerHTML = `<div class="card"><input class="search big-search" id="v-find" type="search" placeholder="Pesquise: BlockPlaceEvent, player move, quebrar bloco, nome do plugin…" aria-label="Pesquisar eventos" autocomplete="off" value="${esc(o.filter || "")}"><div class="chips" id="v-chips"></div></div>
    <div class="grid g4">${stat("Plugins em eventos", ms(cost), `${pct(cost / mspt)} do tick`, level(cost / mspt, 0.1, 0.25))}${stat("Eventos por segundo", known ? fmt(fires, 0) : "–", `${fmt(list.length, 0)} tipos diferentes`)}${stat("O mais frequente", often?.perSecond ? esc(often.name.replace(/Event$/, "")) : "–", often?.perSecond ? `${fmt(often.perSecond, 0)} por segundo` : "")}${stat("Quase sempre cancelado", wasted ? esc(wasted.name.replace(/Event$/, "")) : "nenhum", wasted ? `${pct(wasted.cancelled / wasted.calls, 0)} das vezes` : "nada desperdiçado", wasted ? "warn" : "")}</div>
    ${known ? "" : `<p class="muted">Esta gravação é de uma versão anterior: ela só mostra eventos que algum plugin escuta. Grave outra para ver também quem dispara, quantas vezes e o que é cancelado.</p>`}
    ${card("Eventos que mais pesam", `<div id="v-top"></div>`, "clique para ver os plugins")}${card("Todos os eventos", `<div id="v-table"></div>`, `<span id="v-count"></span>`)}`;
  const open = (e) => { location.hash = `#/r/${r.id}/events/${encodeURIComponent(e.key)}`; };
  const draw = () => {
    const text = $("v-find").value, shown = matchEvents(list, text);
    $("v-count").textContent = text ? `${fmt(shown.length, 0)} de ${fmt(list.length, 0)}` : "clique para abrir";
    openBars($("v-top"), shown.filter((e) => !e.async).slice(0, 12).map((e, i) => ({ label: e.name, sub: eventName(e.name), value: e.perTick, color: color(i), kids: e.plugins.map(([name, v]) => ({ label: name, value: v / 1e6 / r.timings.sampledTicks, pick: () => { location.hash = `#/r/${r.id}/plugins/${encodeURIComponent(name)}`; } })) })), { format: ms, total: mspt, open: text && shown.length < 4 ? 1 : 0, none: text ? "Nenhum plugin gasta tempo nestes eventos." : undefined });
    table($("v-table"), [{ label: "Evento", value: (e) => e.name, html: (e) => `<b>${esc(e.name)}</b>${e.async ? ` ${pill("assíncrono")}` : ""}${e.custom ? ` ${pill("de plugin", "info")}` : ""}<div class="muted small">${esc(eventName(e.name))}</div>` }, { label: "Por tick", num: 1, value: (e) => (e.async ? -1 : e.perTick), html: (e) => (e.async ? "–" : ms(e.perTick)) },
      { label: "Por segundo", num: 1, value: (e) => e.perSecond ?? -1, html: (e) => (e.perSecond == null ? "–" : fmt(e.perSecond, e.perSecond < 10 ? 1 : 0)) }, { label: "Cancelado", num: 1, value: (e) => (e.calls ? e.cancelled / e.calls : 0), html: (e) => (e.calls && e.cancelled ? pct(e.cancelled / e.calls, 0) : "") },
      { label: "Plugins", num: 1, value: (e) => e.plugins.length, html: (e) => e.plugins.length || "" }, { label: "Quem mais gasta", value: (e) => e.plugins[0]?.[0] || "", html: (e) => (e.plugins[0] ? `${esc(e.plugins[0][0])} <small class="muted">${pct(e.plugins[0][1] / Math.max(1, e.cost), 0)}</small>` : `<span class="muted">ninguém escuta</span>`) }], shown, { sort: 1, limit: 30, search: "", onRow: open, empty: `Nenhum evento com “${esc(text)}” disparou nesta gravação.` });
    const never = text ? [...new Set(r.plugins.flatMap((p) => (p.handlers || []).map((h) => h[0])))].filter((n) => !list.some((e) => e.name === n)) : [], quiet = matchEvents(never.map((name) => ({ name, plugins: [] })), text).slice(0, 8);
    $("v-chips").innerHTML = quiet.length ? `<span class="muted small">Escutados por plugins, mas não dispararam:</span> ${quiet.map((e) => `<a class="btn tiny" href="#/r/${r.id}/events/${encodeURIComponent(e.name)}">${esc(e.name)}</a>`).join("")}` : "";
  };
  $("v-find").addEventListener("input", draw);
  $("v-find").addEventListener("keydown", (e) => { if (e.key === "Enter") { const hit = matchEvents(list, $("v-find").value)[0]; if (hit) open(hit); } });
  draw();
  if (matchMedia("(pointer: fine)").matches) $("v-find").focus({ preventScroll: true });
}

function renderEvent(el, r, e, name) {
  const head = `<div class="tools"><a class="btn" href="#/r/${r.id}/events">‹ Todos os eventos</a></div>`, all = registered(r, e?.name || name), plugin = (p) => `<a href="#/r/${r.id}/plugins/${encodeURIComponent(p)}">${esc(p)}</a>`;
  if (!e) {
    el.innerHTML = `${head}${card(esc(name), `<p>${esc(KNOWN[name]?.[1] || "")}</p>${empty(all?.length ? "Não disparou nenhuma vez nos ticks medidos desta gravação." : "Não disparou nesta gravação e nenhum plugin escuta.")}<div id="w-reg"></div>`, esc(eventName(name)))}`;
    if (all?.length) table($("w-reg"), [{ label: "Plugin", value: (h) => h.plugin, html: (h) => plugin(h.plugin) }, { label: "Método", value: (h) => `${simple(h.type)}.${h.method}`, cls: "mono name" }, { label: "Prioridade", value: (h) => h.priority.toLowerCase() }], all, { sort: 0, search: "" });
    return;
  }
  const n = Math.max(1, r.timings.sampledTicks), info = KNOWN[e.name] || [], mspt = Math.max(0.001, r.ticks.avg / 1000), per = (v) => v / 1e6 / n, runs = peakCalls(e), callers = callersOf(e), cancelShare = e.calls ? e.cancelled / e.calls : 0;
  const method = (l) => { const hits = (all || []).filter((h) => h.plugin === l.plugin && h.type === l.type && h.priority === l.priority); return hits.length === 1 ? hits[0] : null; };
  const ran = new Set(e.listeners.map((l) => l.plugin + l.type + l.priority)), idle = (all || []).filter((h) => !ran.has(h.plugin + h.type + h.priority));
  const tips = [];
  if (info[2]) tips.push(["info", "Sobre este evento", info[2], info[3]]);
  const late = e.listeners.filter((l) => l.priority === "MONITOR" && (l.cancels || l.uncancels));
  if (late.length) tips.push(["warn", `${late.map((l) => l.plugin).join(", ")} muda o resultado na última etapa`, "A prioridade MONITOR é só para observar. Mudar ali confunde os outros plugins, que já decidiram com o valor antigo. Avise o autor."]);
  if (cancelShare > 0.5 && e.calls > 50) {
    const who = [...e.listeners].sort((a, b) => b.cancels - a.cancels)[0], waste = e.listeners.filter((l) => method(l) && !method(l).ignore && ORDER.indexOf(l.priority) > ORDER.indexOf(who.priority) && l.priority !== "MONITOR");
    tips.push(["info", `${pct(cancelShare, 0)} das vezes o evento é cancelado${who?.cancels ? `, quase sempre por ${who.plugin}` : ""}`, waste.length ? `Mesmo assim ${[...new Set(waste.map((l) => l.plugin))].join(", ")} continua${waste.length > 1 ? "m" : ""} trabalhando nele depois: com ignoreCancelled = true esse tempo seria poupado.` : "Cancelar cedo, numa prioridade baixa, poupa o trabalho dos outros plugins."]);
  }
  const fired = callers.filter((c) => c.plugin), pluginShare = sum(fired.map((c) => c.value));
  el.innerHTML = `${head}<div class="card"><div class="muted small">${esc(e.type || "Evento")}</div><h2 class="event-title">${esc(e.name)} ${e.async ? pill("assíncrono") : ""} ${e.custom ? pill("criado por um plugin", "info") : ""}</h2>${info[0] ? `<p><b>${esc(info[0])}.</b> ${esc(info[1])}</p>` : `<p class="muted">Sem explicação própria aqui. Veja abaixo quem dispara e quem escuta.</p>`}</div>
    <div class="grid g4">${e.async ? stat("Tempo total", ns(e.cost), "fora da thread principal") : stat("Custo dos plugins", ms(e.perTick), `${pct(e.perTick / mspt, 2)} do tick`, level(e.perTick / mspt, 0.05, 0.15))}${stat("Dispara", e.perSecond == null ? "–" : `${fmt(e.perSecond, e.perSecond < 10 ? 1 : 0)}/s`, e.calls == null ? "não medido nesta versão" : `${fmt(e.calls / n, 1)} por tick medido`)}${stat("Cada vez", runs ? ns(e.cost / runs) : "–", `pior: ${ns(e.max || Math.max(0, ...e.listeners.map((l) => l.max)))}`)}${stat("Cancelado", e.calls == null ? "–" : pct(cancelShare, 0), e.calls == null ? "" : `${fmt(e.cancelled, 0)} de ${fmt(e.calls, 0)} medidos`)}</div>
    ${tips.length ? `<div class="findings" id="w-tips">${tips.map(([lv, title, text, apply]) => `<div class="finding ${lv}"><span class="dot" aria-hidden="true">${lv === "warn" ? "!" : "i"}</span><div><div class="ftitle">${esc(title)}</div><div class="muted">${esc(text)}</div>${suggestions(apply)}</div></div>`).join("")}</div>` : ""}
    <div class="grid g2">${card("Quem gasta tempo neste evento", `<div id="w-plugins"></div>`, "por plugin")}${card("Quem dispara este evento", `<div id="w-callers"></div>`, e.callers ? (pluginShare > 0.01 ? `${pct(pluginShare, 0)} por causa de plugins` : "só o próprio jogo") : "")}</div>
    ${card("Na ordem em que rodam", `<div id="w-list"></div>`, "de LOWEST (primeiro) a MONITOR (último)")}${idle.length ? card("Registrados, mas não rodaram", `<div id="w-idle"></div>`, "o evento pode ter sido cancelado antes, ou é de um tipo vizinho") : ""}`;
  if ($("w-tips")) bindSuggestions($("w-tips"));
  bars($("w-plugins"), e.plugins.map(([label, v]) => ({ label, href: `#/r/${r.id}/plugins/${encodeURIComponent(label)}`, parts: [{ value: v, color: css("--c1") }] })), { format: e.async ? ns : (v) => ms(per(v)) });
  if (callers.length) bars($("w-callers"), callers.slice(0, 40).map((c) => ({ label: c.plugin || ownerOfName(c.source), sub: splitFrame(c.source)[1], tip: c.source, href: c.plugin ? `#/r/${r.id}/plugins/${encodeURIComponent(c.plugin)}` : undefined, parts: [{ value: c.value, color: css(c.plugin ? "--c6" : "--c4") }] })), { format: (v) => pct(v, 0) });
  else $("w-callers").innerHTML = empty("Só gravações da versão nova guardam quem dispara.");
  const cols = [{ label: "Prioridade", num: 0, value: (l) => ORDER.length - ORDER.indexOf(l.priority) + " " + l.plugin, html: (l) => `<span class="mono">${esc(l.priority)}</span>` }, { label: "Plugin", value: (l) => l.plugin, html: (l) => plugin(l.plugin) }, { label: "Código", value: (l) => `${simple(l.type)} ${method(l)?.method || ""}`, html: (l) => `<span title="${esc(l.type)}">${esc(simple(l.type))}${method(l) ? "." + esc(method(l).method) : ""}</span>`, cls: "mono name" },
    e.async ? { label: "Total", num: 1, value: (l) => l.nanos, html: (l) => ns(l.nanos) } : { label: "Por tick", num: 1, value: (l) => l.nanos, html: (l) => ms(per(l.nanos)) }, { label: "Cada vez", num: 1, value: (l) => l.nanos / Math.max(1, l.calls), html: (l) => ns(l.nanos / Math.max(1, l.calls)) }, { label: "Pior", num: 1, value: (l) => l.max, html: (l) => ns(l.max) }, { label: "Cancelou", num: 1, value: (l) => l.cancels || 0, html: (l) => (l.cancels == null ? "–" : l.cancels ? fmt(l.cancels, 0) + "×" : "") }];
  if (e.listeners.length) table($("w-list"), cols, e.listeners, { sort: 0, search: "" }); else $("w-list").innerHTML = empty("Nenhum plugin escuta este evento.");
  if (idle.length) table($("w-idle"), [{ label: "Plugin", value: (h) => h.plugin, html: (h) => plugin(h.plugin) }, { label: "Código", value: (h) => `${simple(h.type)}.${h.method}`, cls: "mono name" }, { label: "Prioridade", value: (h) => h.priority, cls: "mono" }, { label: "Pula cancelados", value: (h) => (h.ignore ? "sim" : "não") }], idle, { sort: 0, search: "" });
}
const peakCalls = (e) => e.calls ?? Math.max(0, ...e.listeners.map((l) => l.calls));
