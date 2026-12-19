// Texts and menus tab: placeholders, scoreboards, menus and chat text: CPU by plugin, packets and events.
import { esc, fmt, sum, ms, bytes, css, level, card, stat, pill, empty, table } from "./util.js";
import { openBars } from "./bars.js";
import { childrenOf, ownerResolver } from "./stacks.js";
import { eventsOf } from "./events.js";

const $ = (id) => document.getElementById(id);
/** id -> [name, colour, code that belongs to it, how to reduce]. The outermost match of a stack decides. */
const TOPICS = {
  placeholders: ["Placeholders", "--c1", /me\.clip\.placeholderapi\./, "Aumente o intervalo de quem pede (placar, tab, hologramas) e tire placeholders que ninguém lê. Os que consultam banco de dados são os piores."],
  scoreboard: ["Placar e tab", "--c4", /\.world\.scores\.|ServerScoreboard|CraftScoreboard|ClientboundSet(Score|Objective|PlayerTeam|DisplayObjective)|PlayerInfoUpdate|TabList/, "Atualize o placar a cada 1 ou 2 segundos em vez de a cada tick, e só as linhas que mudaram."],
  menus: ["Menus e inventários", "--c2", /CraftInventory|AbstractContainerMenu|InventoryView|\.inventory\.\w*Menu|ServerPlayer\.openMenu|handleContainerClick/, "Menus animados redesenham tudo a cada atualização. Aumente o intervalo e atualize só o que mudou."],
  text: ["Montar textos", "--c3", /net\.kyori\.adventure|MiniMessage|\.network\.chat\.|ComponentSerializ|PaperAdventure/, "Textos iguais podem ser montados uma vez e guardados. Evite converter cores e MiniMessage a cada tick."],
};
const PACKETS = [["Placar", ["set_objective", "set_score", "reset_score", "set_player_team", "set_display_objective"], 20], ["Lista de jogadores (tab)", ["player_info_update", "player_info_remove", "tab_list"], 10], ["Barra de chefe", ["boss_event"], 10], ["Títulos e barra de ação", ["set_title_text", "set_subtitle_text", "set_titles_animation", "set_action_bar_text"], 10], ["Menus e inventários", ["open_screen", "container_set_content", "container_set_slot", "container_set_data", "set_cursor_item", "set_player_inventory", "container_close"], 20], ["Chat", ["system_chat", "player_chat", "disguised_chat"], 5], ["Hologramas e dados de entidades", ["set_entity_data"], 100]];

/** Samples by topic -> who asked (outermost plugin) -> who answered (deepest plugin, for placeholders). */
function topics(r) {
  const owner = ownerResolver(r), out = new Map();
  for (const th of r.threads) {
    const kids = childrenOf(th), main = th.name === "Server thread", stack = [[0, null, "", "", false]];
    while (stack.length) {
      let [node, topic, asked, answered, hopper] = stack.pop();
      if (node) {
        const name = r.frames[th.frame[node]] || "", o = owner(th.frame[node]);
        if (/Hopper/.test(name)) hopper = true; // hoppers use inventories too, but they are not menus
        if (o.plugin && !topic && o.name !== "PlaceholderAPI") asked = o.name;
        if (o.plugin && topic && o.name !== "PlaceholderAPI") answered = o.name;
        topic ||= Object.keys(TOPICS).find((k) => TOPICS[k][2].test(name) && !(k === "menus" && hopper)) || null;
        if (topic && th.self[node]) {
          if (!out.has(topic)) out.set(topic, { main: 0, other: 0, who: new Map() });
          const t = out.get(topic), key = asked || answered || "Minecraft e Paper";
          t[main ? "main" : "other"] += th.self[node];
          if (!t.who.has(key)) t.who.set(key, { main: 0, other: 0, answers: new Map() });
          const w = t.who.get(key), a = topic === "placeholders" ? answered || "placeholders internos" : "";
          w[main ? "main" : "other"] += th.self[node];
          if (a) w.answers.set(a, (w.answers.get(a) || 0) + th.self[node]);
        }
      }
      for (const k of kids[node]) stack.push([k, topic, asked, answered, hopper]);
    }
  }
  return out;
}

export function renderScreens(el, r) {
  if (!r.threads.length) { el.innerHTML = empty("Sem amostras de CPU."); return; }
  const found = topics(r), server = r.threads.find((x) => x.name === "Server thread"), all = Math.max(1, server?.total[0] || 1), mspt = r.ticks.avg / 1000, cost = (v) => (v / all) * mspt, samples = sum([...found.values()].map((t) => t.main + t.other));
  const net = r.timings?.network, online = (net?.players || []).filter((p) => p.name), seconds = Math.max(1, sum(online.map((p) => p.seconds))); // per player and second
  const packets = PACKETS.map(([name, types, limit]) => { const rows = (net?.types || []).filter((v) => v[1] === "out" && types.includes(v[0])); return { name, limit, count: sum(rows.map((v) => v[2])), bytes: sum(rows.map((v) => v[3])) }; }).filter((p) => p.count);
  const events = r.timings?.sampledTicks ? eventsOf(r).filter((e) => /^(Inventory(?!Move|Pickup)|PrepareItem|PrepareAnvil|Async(Player)?Chat|AsyncTab|TabComplete|PlayerCommandSend|SignChange)/.test(e.name) && e.cost) : [];
  const card4 = Object.entries(TOPICS).map(([id, [name]]) => { const t = found.get(id); return stat(name, t ? ms(cost(t.main)) : "0 ms", t ? `por tick${t.other ? `, mais ${fmt(t.other, 0)} amostras fora dele` : ""}` : "nenhuma amostra", level(cost(t?.main || 0) / Math.max(0.001, mspt), 0.05, 0.15)); }).join("");
  el.innerHTML = `<div class="grid g4">${card4}</div>${card("Quem gasta com isso", `<div id="x-topics"></div>`, "assunto, quem pede e, nos placeholders, quem responde")}
    <div class="grid g2">${card("Pacotes para cada jogador", `<div id="x-packets"></div>`, "por segundo, em média")}${card("Eventos de menus e chat", `<div id="x-events"></div>`)}</div>
    ${[...found].filter(([, t]) => cost(t.main) / Math.max(0.001, mspt) > 0.03).map(([id]) => `<div class="finding info"><span class="dot" aria-hidden="true">i</span><div><div class="ftitle">${esc(TOPICS[id][0])}</div><div class="muted">${esc(TOPICS[id][3])}</div></div></div>`).join("")}
    <p class="muted small">Tempos estimados por ${fmt(samples, 0)} amostras de CPU${samples < 40 ? ", poucas: trate como ordem de grandeza" : ""}. Porcentagens são da thread principal; o que roda fora dela conta à parte e não causa lag direto.</p>`;
  openBars($("x-topics"), [...found].map(([id, t]) => ({ label: TOPICS[id][0], value: t.main + t.other, color: css(TOPICS[id][1]), kids: [...t.who].map(([name, w]) => ({ label: name, sub: w.other > w.main ? "quase tudo fora do tick" : "", value: w.main + w.other, kids: [...w.answers].map(([label, value]) => ({ label, value })) })) })), { format: (v) => fmt(v, 0) + " am.", total: all, open: 1, none: "Nenhuma amostra passou por placeholders, placares, menus ou textos." });
  if (packets.length) table($("x-packets"), [{ label: "Assunto", value: (p) => p.name }, { label: "Pacotes", num: 1, value: (p) => p.count / seconds, html: (p) => pill(fmt(p.count / seconds, 1) + "/s", p.count / seconds > p.limit ? "warn" : "") }, { label: "Tamanho", num: 1, value: (p) => p.bytes / seconds, html: (p) => bytes(p.bytes / seconds) + "/s" }, { label: "Razoável até", num: 1, value: (p) => p.limit, html: (p) => `${p.limit}/s` }], packets, { sort: 1, search: "" });
  else $("x-packets").innerHTML = empty("Nenhum pacote desses foi enviado.");
  if (events.length) table($("x-events"), [{ label: "Evento", value: (e) => e.name, html: (e) => `<a href="#/r/${r.id}/events/${encodeURIComponent(e.key)}">${esc(e.name)}</a>` }, { label: "Quem gasta", value: (e) => e.plugins[0]?.[0] || "" }, { label: "Cada vez", num: 1, value: (e) => e.cost / Math.max(1, e.calls || e.listeners[0]?.calls || 1), html: (e) => ms(e.cost / 1e6 / Math.max(1, e.calls || e.listeners[0]?.calls || 1)) }], events, { sort: 2, search: "" });
  else $("x-events").innerHTML = empty("Nenhum plugin tratou eventos de menu ou chat nos ticks medidos.");
}
