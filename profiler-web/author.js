// A summary ready to paste in the plugin author's Discord or issue page, in Portuguese or English.
import { fmt, dur, avg, peak, column, segments, splitFrame } from "./util.js";
import { childrenOf, ownerResolver, LIBRARIES } from "./stacks.js";
import { show } from "./explain-panel.js";

const TEXT = {
  en: {
    title: (p) => `Performance report: ${p}`, server: "Server", recording: "Recording", only: (a, b) => ` (seconds ${a} to ${b} only)`, samples: "CPU samples of the plugin", load: "Load", players: "players at most", entities: "entities",
    cost: (share, thread, ms) => `The plugin and what it asks the server to do use **${share} of ${thread}**${ms ? `, about **${ms} ms per tick**` : ""}.`,
    events: "Slowest event handlers (measured)", tasks: "Slowest scheduled tasks (measured)", perTick: "ms per tick", calls: "calls", worst: "worst",
    path: "Heaviest path", pathNote: "share of the thread, children are called by the line above", own: "Plugin methods where the time is spent (own time, without what they call)", from: "called from", tool: "Made with Dream Profiler (CPU sampling).",
  },
  pt: {
    title: (p) => `Relatório de desempenho: ${p}`, server: "Servidor", recording: "Gravação", only: (a, b) => ` (só dos segundos ${a} a ${b})`, samples: "Amostras de CPU do plugin", load: "Carga", players: "jogadores no pico", entities: "entidades",
    cost: (share, thread, ms) => `O plugin e o que ele pede ao servidor usam **${share} da ${thread}**${ms ? `, cerca de **${ms} ms por tick**` : ""}.`,
    events: "Eventos mais lentos (medidos)", tasks: "Tarefas agendadas mais lentas (medidas)", perTick: "ms por tick", calls: "chamadas", worst: "pior",
    path: "Caminho mais pesado", pathNote: "parte da thread; cada linha é chamada pela de cima", own: "Métodos do plugin onde o tempo é gasto (tempo próprio, sem o que eles chamam)", from: "chamado por", tool: "Feito com o Dream Profiler (amostragem de CPU).",
  },
};

/** No player names, worlds or coordinates go in: the text is made to be shared. */
export function authorText(r, th, plugin, { range, mspt, server }, lang) {
  const T = TEXT[lang], locale = lang === "en" ? "en-US" : "pt-BR", num = (v, d = 2) => Number(v).toLocaleString(locale, { maximumFractionDigits: d });
  const base = th.base || th.total[0] || 1, share = (v) => num((v / base) * 100, v / base < 0.01 ? 2 : 1) + "%", info = r.plugins.find((p) => p.name === plugin), owner = ownerResolver(r), kids = childrenOf(th);
  const name = (node) => r.frames[th.frame[node]] || "", hidden = (node) => /(^|\.)0x/.test(name(node));
  const out = [`# ${T.title(plugin)}${info?.version ? " " + info.version : ""}`, "", T.cost(share(th.total[0]), th.name, server ? num((th.total[0] / base) * mspt) : ""), "",
    `- ${T.server}: ${r.meta.server} · Java ${r.system.java}`, `- ${T.recording}: ${dur(r.meta.durationMs)}${range ? T.only(...range) : ""} · TPS ${num(avg(column(r, "tps")), 1)} · MSPT ${num(mspt, 1)}`,
    `- ${T.load}: ${num(peak(column(r, "players")), 0)} ${T.players}, ${num(avg(column(r, "entities")), 0)} ${T.entities}`, `- ${T.samples}: ${num(th.total[0], 0)}`];

  const t = r.timings?.sampledTicks ? r.timings : null, per = (v) => num(v / 1e6 / t.sampledTicks, 3);
  if (t && server && !range) { // exact numbers cover the whole recording
    const events = t.listeners.filter((l) => l[0] === plugin && l[4] > 0).sort((a, b) => b[4] - a[4]).slice(0, 6), tasks = t.tasks.filter((k) => k[0] === plugin && k[2] > 0).sort((a, b) => b[2] - a[2]).slice(0, 6);
    if (events.length) out.push("", `## ${T.events}`, ...events.map((l) => `- \`${l[1]}\`${l[2] ? ` (\`${l[2]}\`)` : ""}: ${per(l[4])} ${T.perTick}`));
    if (tasks.length) out.push("", `## ${T.tasks}`, ...tasks.map((k) => `- \`${k[1]}\`: ${per(k[2])} ${T.perTick}`));
  }

  // the path starts at the plugin's first method; calls that only pass the work on are skipped
  const lines = [], small = th.total[0] * 0.04;
  const walk = (node, depth) => {
    if (lines.length >= 40 || depth > 18) return;
    let end = node;
    while (kids[end].length && th.total[kids[end][0]] >= 0.97 * th.total[end] && owner(th.frame[kids[end][0]]).name !== plugin) end = kids[end][0];
    while (end !== node && hidden(end)) end = th.parent[end];
    if (!hidden(node)) { lines.push(`${"  ".repeat(depth)}${share(th.total[node])} ${depth ? splitFrame(name(node))[1] : name(node)}${end !== node ? ` > ${splitFrame(name(end))[1]}` : ""}`); depth++; }
    for (const k of kids[end]) if (th.total[k] >= small && !LIBRARIES.has(owner(th.frame[k]).name)) walk(k, depth);
  };
  const starts = [], search = [0];
  while (search.length) { const n = search.pop(); if (n && owner(th.frame[n]).name === plugin) starts.push(n); else search.push(...kids[n]); }
  starts.sort((a, b) => th.total[b] - th.total[a]);
  for (const n of starts.slice(0, 4)) {
    if (th.total[n] < small) break;
    let c = th.parent[n];
    while (c > 0 && (hidden(c) || LIBRARIES.has(owner(th.frame[c]).name))) c = th.parent[c];
    if (lines.length) lines.push("");
    if (c > 0) lines.push(`[${T.from} ${name(c)}]`);
    walk(n, 0);
  }
  if (lines.length) out.push("", `## ${T.path}`, `_${T.pathNote}_`, "```", ...lines, "```");

  const own = new Map();
  for (let i = 1; i < th.frame.length; i++) if (th.self[i] && owner(th.frame[i]).name === plugin && !hidden(i)) own.set(name(i), (own.get(name(i)) || 0) + th.self[i]);
  if (own.size) out.push("", `## ${T.own}`, ...[...own].sort((a, b) => b[1] - a[1]).slice(0, 8).map(([n, v]) => `- \`${n}\`: ${share(v)}`));
  out.push("", `_${T.tool}_`);
  return out.join("\n");
}

export function authorPanel(r, th, plugin, opt) {
  show(plugin, "Resumo para o autor", `<p>Cole no Discord ou na página de problemas do plugin. Não leva nomes de jogadores, mundos nem coordenadas, mas leia antes de enviar.</p>
    <div class="tools"><div id="a-lang"></div><button class="btn primary" type="button" id="a-copy">Copiar</button></div><textarea id="a-text" readonly aria-label="Resumo" style="margin-top:12px"></textarea><p class="muted small" id="a-size"></p>`);
  const write = (lang) => {
    const text = authorText(r, th, plugin, opt, lang);
    document.getElementById("a-text").value = text;
    document.getElementById("a-copy").dataset.copy = text;
    document.getElementById("a-size").textContent = `${fmt(text.length, 0)} caracteres${text.length > 2000 ? ". Passa do limite de uma mensagem do Discord (2.000): envie em partes ou como arquivo" : ""}.`;
  };
  segments(document.getElementById("a-lang"), [["en", "Inglês"], ["pt", "Português"]], "en", write);
  write("en");
}
