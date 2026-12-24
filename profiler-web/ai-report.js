// One text with the whole report, organised for an AI assistant: what is measured, what is normal, what stands out.
import { fmt, pct, avg, sum, peak, dur, ms, ns, short, simple, splitFrame, column } from "./util.js";
import { bySubject } from "./explain.js";
import { hotChunks } from "./diagnose.js";
import { eventsOf, callersOf } from "./events.js";
import { pluginList } from "./plugins.js";
import { commandsOf } from "./commands.js";
import { waitsOf, KINDS } from "./blocking.js";
import { playerCosts } from "./players.js";
import { SETTINGS, tuning } from "./tuning.js";
import { moduleSections } from "./modules.js";
import { show } from "./explain-panel.js";
import { fullSections } from "./ai-full.js";

const text = (html) => String(html || "").replace(/<[^>]+>/g, "").replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&amp;/g, "&");
const tableOf = (head, rows) => (rows.length ? [`| ${head.join(" | ")} |`, `|${head.map(() => "---").join("|")}|`, ...rows.map((x) => `| ${x.map((v) => String(v ?? "").replace(/\|/g, "/").replace(/\s+/g, " ")).join(" | ")} |`)] : ["Nada medido."]);
const state = (v, ok, bad) => (v <= ok ? "normal" : v <= bad ? "ATENÇÃO" : "PROBLEMA");

/** opt: { names: keep player, world names and places, focus: what the person wants to solve, full: every thread, method and list }. */
export async function aiText(r, findings, health, opt = {}) {
  const t = r.timings?.sampledTicks ? r.timings : null, mspt = r.ticks.avg / 1000, per = (v) => v / 1e6 / Math.max(1, t?.sampledTicks || 1), server = r.threads.find((x) => x.name === "Server thread"), P = r.ticks.percentiles, share = (v) => pct(v / Math.max(0.001, mspt));
  const top = (list, n) => (opt.full ? list : list.slice(0, n)), least = (v) => (opt.full ? 0 : v);
  const players = (t?.network?.players || []).filter((p) => p.name), known = players.map((p) => p.name), alias = (name) => { if (opt.names) return name; if (!known.includes(name)) known.push(name); return `Jogador ${known.indexOf(name) + 1}`; };
  // only the sentences of the diagnosis mention people and places: nothing else is touched
  const clean = (s) => {
    if (opt.names) return s;
    let out = s.replace(/Chunk -?\d+, -?\d+ em/g, "Um chunk em").replace(/\(blocos -?\d+, -?\d+\)/g, "(lugar oculto)");
    r.worlds.forEach((w, i) => { out = out.replaceAll(` em ${w.name}`, ` no mundo ${i + 1} (${w.env || "?"})`); });
    for (const p of [...players].sort((x, y) => y.name.length - x.name.length)) out = out.replaceAll(p.name, alias(p.name));
    return out;
  };
  // names of threads and stages carry the world or the player as a whole word
  const mask = (s) => {
    if (opt.names) return s;
    const hide = (text, name, other) => text.replace(new RegExp(`(?<![\\w.])${name.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}(?![\\w.])`, "g"), () => other);
    r.worlds.forEach((w, i) => { s = hide(s, w.name, `mundo ${i + 1}`); });
    for (const p of players) s = hide(s, p.name, alias(p.name));
    return s;
  };
  const tps = avg(column(r, "tps")), heap = peak(column(r, "heapUsed")), gc = sum(r.gc.map((g) => g.pauseMs)), longest = peak(r.gc.map((g) => g.longestPauseMs)), seconds = Math.max(1, r.meta.durationMs / 1000), count = avg(column(r, "entities"));
  const out = ["# Análise de desempenho de um servidor de Minecraft", "", "## O que eu quero de você", "", `Você é especialista em desempenho de servidores Minecraft (Paper). Abaixo está uma gravação do profiler do meu servidor. ${opt.focus ? `**Meu objetivo: ${opt.focus.trim()}**` : "Diga onde devo mexer para o servidor ficar mais leve."}`, "",
    "1. Diga em uma frase se o servidor está saudável.", "2. Liste os gargalos reais, do maior para o menor, com o número que prova cada um.", "3. Para cada gargalo, diga o que mudar (configuração, plugin, farm ou código), quanto espero ganhar e o que posso perder.", "4. Diga o que parece estranho mas é normal, para eu não perder tempo.", "5. Se faltar um dado para ter certeza, diga qual. Não invente números nem configurações que não estejam aqui ou na documentação oficial.", "",
    "## Como ler", "", "- Um tick tem 50 ms. Só o que roda na **thread principal** causa lag direto; o que é assíncrono só disputa CPU.", `- Tempos “por tick” são médias medidas em ${t ? fmt(t.sampledTicks, 0) : 0} ticks. “% do tick” é em relação ao tempo médio do tick, não aos 50 ms.`, "- Porcentagens de CPU vêm de amostras: abaixo de umas 20 amostras, trate como ordem de grandeza.", t?.events ? "- Cada tempo de evento ou tarefa não inclui outros eventos que rodaram dentro dele, então as linhas podem ser somadas." : "- Um tempo inclui o que ele chama: eventos disparados dentro de outro evento contam nos dois.", "- As faixas de “normal” são regras práticas, não limites exatos.", "",
    "## Servidor", "", `- ${r.meta.server}, Java ${r.system.java}, ${r.system.os}, ${r.system.cores} núcleos, heap de ${fmt(r.system.maxHeap / 1073741824, 1)} GB, GC ${(r.system.gc || []).join(", ")}`, `- Distâncias: visão ${r.meta.viewDistance}, simulação ${r.meta.simulationDistance}. Template: ${r.meta.template}`, `- Gravação de ${dur(r.meta.durationMs)}, até ${fmt(peak(column(r, "players")), 0)} jogadores, ${fmt(count, 0)} entidades e ${fmt(avg(column(r, "chunks")), 0)} chunks em média${r.meta.trigger ? ". Gravada automaticamente durante um lag" : ""}`, `- Opções da JVM: ${(r.system.flags || []).filter((f) => !/[\\/]/.test(f)).join(" ") || "nenhuma"}`, "",
    "## Saúde geral", "", ...tableOf(["Medida", "Valor", "Normal", "Situação"], [["TPS médio", fmt(tps, 2), "19,8 a 20", state(20 - tps, 0.2, 1)], ["Tempo médio do tick (MSPT)", fmt(mspt, 1) + " ms", "até 30 ms", state(mspt, 30, 50)], ["99% dos ticks abaixo de", fmt(P.p99 / 1000, 1) + " ms", "até 50 ms", state(P.p99 / 1000, 50, 100)], ["Pior tick", fmt(P.max / 1000, 0) + " ms", "até 100 ms", state(P.max / 1000, 100, 500)], ["Ticks acima de 50 ms", pct(r.ticks.spikes.length / Math.max(1, r.ticks.count), 2), "até 0,1%", state(r.ticks.spikes.length / Math.max(1, r.ticks.count), 0.001, 0.01)],
      ["Memória no pico", pct(heap / r.system.maxHeap, 0) + " do heap", "até 85%", state(heap / r.system.maxHeap, 0.85, 0.93)], ["Tempo em pausas do GC", pct(gc / Math.max(1, r.meta.durationMs), 2), "até 1%", state(gc / Math.max(1, r.meta.durationMs), 0.01, 0.05)], ["Maior pausa do GC", fmt(longest, 0) + " ms", "até 100 ms", state(longest, 100, 250)]]), "", `Nota do profiler: ${health}/100.`];
  const section = (title, ...lines) => out.push("", `## ${title}`, "", ...lines);

  section("O que o diagnóstico automático apontou", ...(top(findings.filter((f) => f.level !== "good"), 14).map((f) => `- [${{ bad: "grave", warn: "aviso", info: "informação" }[f.level]}] ${clean(`${f.title}. ${f.evidence}`)}${f.fix ? ` Sugestão: ${text(f.fix)}` : ""}`) || []), ...(findings.some((f) => f.level !== "good") ? [] : ["Nenhum problema."]));

  if (server) {
    const areas = bySubject(r, server), all = Math.max(1, server.total[0]), self = new Map();
    section(`CPU da thread principal por assunto (${fmt(all, 0)} amostras)`, ...tableOf(["Área", "Assunto", "Parte", "≈ ms por tick"], areas.flatMap((a) => a.subjects.filter((s) => s.value / all >= least(0.01)).map((s) => [a.name, s.subject.name, pct(s.value / all), fmt((s.value / all) * mspt, 2)]))));
    for (let i = 1; i < server.frame.length; i++) if (server.self[i]) self.set(server.frame[i], (self.get(server.frame[i]) || 0) + server.self[i]);
    if (!opt.full) section("Métodos onde a thread principal mais ficou (tempo próprio)", ...tableOf(["Método", "Parte"], [...self].sort((a, b) => b[1] - a[1]).slice(0, 20).map(([f, v]) => [`\`${r.frames[f]}\``, pct(v / all)])));
  }
  if (t) {
    const merge = (key) => { const m = new Map(); for (const w of t.worlds) for (const [type, nanos, calls, max] of w[key]) { const v = m.get(type) || [0, 0, 0]; m.set(type, [v[0] + nanos, v[1] + calls, Math.max(v[2], max)]); } return [...m].sort((a, b) => b[1][0] - a[1][0]).filter(([, v]) => per(v[0]) >= least(0.01)).slice(0, opt.full ? Infinity : 12).map(([type, v]) => [short(type), fmt(v[1] / t.sampledTicks, 1), ms(per(v[0])), share(per(v[0])), ns(v[0] / Math.max(1, v[1]))]); };
    const head = ["Tipo", "Quantos por tick", "Por tick", "% do tick", "Cada um"];
    section("Entidades", ...tableOf(head, merge("entityTypes"))); section("Blocos com função", ...tableOf(head, merge("blockTypes")));
    const plugins = pluginList(r).filter((p) => opt.full || p.events + p.tasks >= 0.001 || p.cpu >= 0.001 || p.async >= 0.05);
    section(`Plugins (${r.plugins.length} instalados: ${r.plugins.map((p) => `${p.name} ${p.version}${p.enabled ? "" : " (desativado)"}`).join(", ") || "nenhum"})`, ...tableOf(["Plugin", "Eventos por tick", "Tarefas por tick", "% do tick", "CPU principal", "CPU assíncrona"], top(plugins, 15).map((p) => [p.name, ms(p.events), ms(p.tasks), share(p.events + p.tasks), pct(p.cpu, 2), fmt(p.async, 2) + " s/min"])));
    section("Eventos que mais custam aos plugins", ...tableOf(["Evento", "Por segundo", "Por tick", "Cancelado", "Plugins (parte do custo)", "Quem dispara"], top(eventsOf(r).filter((e) => !e.async && e.perTick >= least(0.002)), 15).map((e) => [e.name, e.perSecond == null ? "?" : fmt(e.perSecond, 1), ms(e.perTick), e.calls ? pct(e.cancelled / e.calls, 0) : "?", top(e.plugins, 3).map(([n, v]) => `${n} ${pct(v / Math.max(1, e.cost), 0)}`).join(", "), top(callersOf(e), 2).map((c) => `${c.plugin || splitFrame(c.source)[1]} ${pct(c.value, 0)}`).join(", ")])));
    if (t.tasks.length) section("Tarefas de plugins na thread principal", ...tableOf(["Plugin", "Tarefa", "Por tick", "Cada vez", "Pior"], top(t.tasks, 10).map((k) => [k[0], `\`${simple(k[1])}\``, ms(per(k[2])), ns(k[2] / Math.max(1, k[3])), ns(k[4])])));
    const commands = commandsOf(r), waits = waitsOf(r), costs = playerCosts(r).players;
    if (commands.length) section("Comandos", ...tableOf(["Comando", "Plugin", "Usos", "Cada vez", "Pior"], top(commands, 12).map((c) => [c.name, c.plugin, fmt(c.calls, 0), ms(c.total / c.calls), ms(c.max)])));
    if (waits.length) section("Vezes em que a thread principal parou para esperar", ...tableOf(["Quem", "Motivo", "Onde no código", "Vezes", "Maior", "Total"], top(waits, 12).map((w) => [w.owner, KINDS[w.kind][0], `\`${w.where}\``, fmt(w.count, 0), ms(w.max), ms(w.total)])));
    if (costs.length) section("Custo do mundo em volta de cada jogador", ...tableOf(["Jogador", "Por tick", "Só dele", "O que pesa"], top(costs, 10).map((p) => [alias(p.name), ms(p.shared), ms(p.alone), [...p.parts].sort((a, b) => b[1] - a[1]).slice(0, 3).map((x) => short(x[0])).join(", ")])));
    if (t.aiTicks && t.ai?.length) section("IA dos mobs", ...tableOf(["Mob", "Tarefa", "Por tick"], top(t.ai, 10).map((a) => [short(a[0]), simple(a[2]), ms((a[3] + a[5]) / 1e6 / t.aiTicks)])));
    section("Chunks mais caros", ...tableOf(["Chunk", "Por tick", "% do tick", "Entidades", "Blocos com função", "O que pesa"], top(hotChunks(r), 8).map((c, i) => [opt.names ? `${c.world} ${c.x}, ${c.z} (blocos ${c.x * 16}, ${c.z * 16})` : `nº ${i + 1} do mapa`, ms(c.ms), share(c.ms), fmt(c.entities, 0), fmt(c.blocks, 0), top(c.types, 3).map((x) => short(x[0])).join(", ")])));
    const created = sum(Object.values(t.newChunkCount || {})), io = t.chunkIo, av = (k) => (io[k]?.[1] ? ns(io[k][0] / io[k][1]) : "–");
    section("Chunks, disco e rede", `- Terreno novo: ${fmt(created, 0)} chunks (${fmt(created / (seconds / 60), 0)} por minuto)`, `- Médias por chunk: ler ${av("read")}, montar ${av("parse")}, gravar ${av("write")}`, ...top(players, 10).map((p) => `- ${alias(p.name)}: recebe ${fmt(p.out[1] / Math.max(1, p.seconds) / 1024, 0)} KB/s, envia ${fmt(p.in[0] / Math.max(1, p.seconds), 0)} pacotes/s, ping ${p.ping < 0 ? "?" : p.ping + " ms"}`));
  }
  if (r.ticks.spikes.length) {
    const traces = new Map((r.spikeTraces || []).filter((s) => s.samples).map((s) => [s.tick, s]));
    section("Piores picos de lag", ...tableOf(["Quando", "Duração", "GC perto", "O que a thread principal fazia"], top([...r.ticks.spikes].sort((a, b) => b[2] - a[2]), 8).map((s) => { const tr = traces.get(s[0]), near = r.gc.filter((g) => Math.abs(g.t - s[1]) <= Math.max(2000, s[2] / 1000)); return [dur(s[1]), fmt(s[2] / 1000, 0) + " ms", near.length ? fmt(sum(near.map((g) => g.pauseMs)), 0) + " ms" : "não", tr ? bySubject(r, { ...tr, name: "pico" }).flatMap((a) => a.subjects).sort((a, b) => b.value - a.value).slice(0, 3).map((x) => `${x.subject.name} ${pct(x.value / tr.samples, 0)}`).join(", ") : "sem amostras"]; })));
  }
  for (const m of moduleSections(r, tableOf, opt.full)) section(m.title, ...(opt.full ? m.lines.map(mask) : m.lines));
  if (opt.full) for (const s of fullSections(r, { tableOf, names: opt.names, alias, mask })) section(...s);
  const now = await tuning();
  if (now) section("Configurações que posso mudar (valores de agora)", "Estas ficam no `dream.yml` e podem ser trocadas com o servidor ligado. −1 = padrão do Minecraft ou do Paper.", "", ...tableOf(["Chave", "Valor", "O que faz", "Cuidado"], now.items.filter((i) => opt.full || SETTINGS[i.key]).map((i) => [`\`${i.key}\``, i.value, SETTINGS[i.key]?.[1] ?? "–", SETTINGS[i.key]?.[2] ?? "–"])));
  return out.join("\n");
}

const PREVIEW = 200_000; // characters shown in the box: a longer text makes the page slow
export function aiPanel(r, findings, health) {
  show("Relatório para IA", "Texto pronto", `<p>Cole numa conversa com uma IA, como o Claude. O texto já explica os números, o que é normal e o que você quer de resposta.</p>
    <label class="small" for="x-focus">O que você quer resolver? (opcional)</label><input class="search" id="x-focus" placeholder="Ex.: lag quando entram 50 jogadores" style="width:100%;margin:4px 0 10px">
    <label class="small"><input type="checkbox" id="x-names"> incluir nomes de jogadores, mundos e coordenadas</label>
    <br><label class="small"><input type="checkbox" id="x-full"> completo: todas as threads, todos os métodos e as listas inteiras</label>
    <div class="tools" style="margin-top:12px"><button class="btn primary" type="button" id="x-copy">Copiar</button><button class="btn" type="button" id="x-save">Baixar .md</button></div><textarea id="x-text" readonly aria-label="Relatório" style="margin-top:12px"></textarea><p class="muted small" id="x-size"></p>`);
  const $ = (id) => document.getElementById(id);
  let last = 0, whole = "", timer = 0;
  const write = async () => {
    const mine = ++last;
    $("x-size").textContent = "Montando o texto…";
    await new Promise((ok) => setTimeout(ok, 30)); // lets the page draw the line above
    if (mine !== last || !$("x-text")) return;
    const value = await aiText(r, findings, health, { names: $("x-names").checked, focus: $("x-focus").value, full: $("x-full").checked });
    if (mine !== last || !$("x-text")) return;
    whole = value;
    $("x-text").value = value.length > PREVIEW ? `${value.slice(0, PREVIEW)}\n\n[A prévia para aqui. Copiar e Baixar levam o texto inteiro.]` : value; $("x-copy").dataset.copy = value;
    $("x-size").textContent = `${fmt(value.length, 0)} caracteres, perto de ${fmt(value.length / 3 / 1000, 0)} mil tokens. Leva nomes e versões dos plugins e as configurações do servidor.${value.length > PREVIEW ? " É grande demais para colar em muitas IAs: baixe o .md e anexe." : ""}`;
  };
  $("x-focus").addEventListener("input", () => { clearTimeout(timer); timer = setTimeout(write, 300); }); for (const id of ["x-names", "x-full"]) $(id).addEventListener("change", write);
  $("x-save").addEventListener("click", async () => { clearTimeout(timer); await write(); const a = document.createElement("a"); a.href = URL.createObjectURL(new Blob([whole], { type: "text/markdown" })); a.download = `analise-${r.id}.md`; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 1000); });
  write();
}
