// What only the complete text for an AI has: every thread with every method, and the lists no summary shows.
import { fmt, pct, ms, ns, bytes, dur, short, simple } from "./util.js";
import { ownerResolver, childrenOf } from "./stacks.js";
import { eventsOf } from "./events.js";
import { waitsOf, KINDS } from "./blocking.js";
import { commandsOf } from "./commands.js";

const TREE_SHARE = 0.01; // smaller branches stay out of the call tree: written in full it has many megabytes

/** Every method of a thread: samples that ended in it (self) and samples that passed through it (total, once per sample). */
export function methodsOf(thread) {
  const { frame, parent, total, self } = thread, out = new Map();
  for (let i = 1; i < frame.length; i++) {
    const f = frame[i], v = out.get(f) || [0, 0];
    let up = parent[i];
    while (up > 0 && frame[up] !== f) up = parent[up]; // a recursive call is already counted by the outer one
    v[0] += self[i];
    if (up <= 0) v[1] += total[i];
    out.set(f, v);
  }
  return [...out].map(([f, [own, all]]) => ({ frame: f, self: own, total: all })).sort((a, b) => b.self - a.self || b.total - a.total);
}

/** The heavy part of the call tree. A method with a single heavy child that keeps every sample shares its line. */
function treeLines(r, thread) {
  const kids = childrenOf(thread), all = Math.max(1, thread.total[0]), least = Math.max(1, all * TREE_SHARE), lines = [], stack = kids[0].filter((k) => thread.total[k] >= least).reverse().map((k) => [k, 0]);
  while (stack.length) {
    let [node, depth] = stack.pop();
    const names = [r.frames[thread.frame[node]]], value = thread.total[node];
    let heavy = kids[node].filter((k) => thread.total[k] >= least);
    while (heavy.length === 1 && thread.total[heavy[0]] === value) { node = heavy[0]; names.push(r.frames[thread.frame[node]]); heavy = kids[node].filter((k) => thread.total[k] >= least); }
    lines.push(`${" ".repeat(depth)}${pct(value / all, 1)} ${names.join(" > ")}`);
    for (const k of heavy.reverse()) stack.push([k, depth + 1]);
  }
  return lines;
}

/** Sections [title, ...lines]. o: { tableOf, names, alias(player), mask(text with names of worlds or players) }. */
export function fullSections(r, o) {
  const { tableOf, mask } = o, t = r.timings?.sampledTicks ? r.timings : null, out = [], add = (title, ...lines) => out.push([title, ...lines]), owner = ownerResolver(r);
  const n = Math.max(1, t?.sampledTicks || 1), per = (v) => ms(v / 1e6 / n), each = (nanos, calls) => ns(nanos / Math.max(1, calls)), world = (name) => mask(name);

  const everyone = r.threads.reduce((a, th) => a + th.samples, 0) || 1;
  add(`Todas as threads (${r.threads.length})`, "Threads que só mudam no número estão somadas (`#`). Uma thread sem amostras não aparece.", "", ...tableOf(["Thread", "Amostras", "Parte de todas"], r.threads.map((th) => [mask(th.name), fmt(th.samples, 0), pct(th.samples / everyone, 2)])));
  for (const th of r.threads) {
    const all = Math.max(1, th.total[0]), methods = methodsOf(th), tree = treeLines(r, th);
    add(`Thread ${mask(th.name)}: todos os ${fmt(methods.length, 0)} métodos (${fmt(th.samples, 0)} amostras)`, "Próprio = a thread estava no método. Total = no método ou em algo que ele chamou; totais não podem ser somados.",
      ...(th.truncated ? [`${fmt(th.truncated, 0)} amostras ficaram com o caminho cortado.`] : []), "",
      ...tableOf(["Método", "De quem", "Próprio", "Total", "Amostras próprias", "Amostras no total"], methods.map((m) => [`\`${r.frames[m.frame]}\``, owner(m.frame).name, pct(m.self / all, 2), pct(m.total / all, 2), m.self, m.total])),
      "", `**Árvore de chamadas (só caminhos com ${pct(TREE_SHARE, 0)} ou mais da thread; “>” = chama)**`, "", "```", ...tree, "```");
  }

  if (t) {
    const st = t.stages;
    if (st?.name?.length) {
      const kids = st.name.map(() => []), roots = [], lines = [];
      st.name.forEach((_, i) => { (st.parent[i] >= 0 && st.parent[i] !== i ? kids[st.parent[i]] : roots).push(i); });
      const walk = (i, d) => { lines.push([`${"· ".repeat(d)}${mask(st.name[i])}`, ms(st.nanos[i] / 1e6 / Math.max(1, st.ticks)), fmt(st.calls[i] / Math.max(1, st.ticks), 2)]); kids[i].sort((a, b) => st.nanos[b] - st.nanos[a]).forEach((k) => walk(k, d + 1)); };
      roots.forEach((i) => walk(i, 0));
      add("Etapas do tick", "Cada “·” é um nível para dentro. O tempo inclui as etapas de dentro.", "", ...tableOf(["Etapa", "Por tick", "Vezes por tick"], lines));
    }
    const place = (x, y, z) => (o.names ? [`${x}, ${y}, ${z}`] : []), where = o.names ? ["Lugar"] : [];
    for (const w of t.worlds) {
      if (w.entities.length) add(`Entidades mais caras, uma por uma (${world(w.name)}, ${fmt(w.entities.length, 0)} de ${fmt(w.entityCount, 0)})`, ...tableOf(["Tipo", ...where, "Por tick", "Cada vez", "Pior"], w.entities.map((e) => [short(e[0]), ...place(e[2], e[3], e[4]), per(e[5]), each(e[5], e[6]), ns(e[7])])));
      if (w.blocks.length) add(`Blocos com função mais caros, um por um (${world(w.name)}, ${fmt(w.blocks.length, 0)} de ${fmt(w.blockCount, 0)})`, ...tableOf(["Tipo", ...where, "Por tick", "Cada vez", "Pior"], w.blocks.map((b) => [short(b[0]), ...place(b[1], b[2], b[3]), per(b[4]), each(b[4], b[5]), ns(b[6])])));
    }
    const listeners = eventsOf(r).flatMap((e) => e.listeners.map((l) => ({ ...l, event: e.name, async: e.async }))).sort((a, b) => a.async - b.async || b.nanos - a.nanos);
    if (listeners.length) add("Todos os ouvintes de eventos", ...tableOf(["Plugin", "Evento", "Classe", "Prioridade", "Thread", "Por tick medido", "Vezes", "Cada vez", "Pior", "Cancelou"], listeners.map((l) => [l.plugin, l.event, `\`${l.type}\``, l.priority, l.async ? "assíncrona" : "principal", per(l.nanos), l.calls, each(l.nanos, l.calls), ns(l.max), l.cancels ?? "?"])));
    const silent = eventsOf(r).filter((e) => !e.listeners.length && e.calls);
    if (silent.length) add("Eventos que dispararam sem ouvinte medido", ...tableOf(["Evento", "Vezes por segundo", "Cancelado"], silent.map((e) => [e.name, fmt(e.perSecond, 1), e.cancelled])));
    if (t.asyncTasks?.length) add("Tarefas assíncronas de plugins", ...tableOf(["Plugin", "Tarefa", "Tempo total", "CPU total", "Vezes", "Cada vez", "Pior"], t.asyncTasks.map((k) => [k[0], `\`${k[1]}\``, ns(k[2]), ns(k[5]), k[3], each(k[2], k[3]), ns(k[4])])));
    const uses = commandsOf(r).flatMap((c) => c.senders.map((s) => [c.name, s.raw.startsWith("[") ? s.name : o.alias(s.raw), s.calls, ms(s.total), ms(s.max)]));
    if (uses.length) add("Quem usou cada comando", ...tableOf(["Comando", "Quem", "Usos", "Total", "Pior"], uses));
    const stats = (map) => Object.entries(map || {}).sort((a, b) => b[1][0] - a[1][0]).map(([name, [nanos, calls, max]]) => [name, ns(nanos), fmt(calls, 0), each(nanos, calls), ns(max)]);
    add("Geração de chunks por etapa (todas as threads)", ...tableOf(["Etapa", "Total", "Vezes", "Cada vez", "Pior"], stats(t.generation)));
    add("Leitura e gravação de chunks por etapa", ...tableOf(["Etapa", "Total", "Vezes", "Cada vez", "Pior"], stats(t.chunkIo)));
    const packets = (list) => tableOf(["Pacote", "Direção", "Quantos", "Tamanho"], (list || []).map(([name, way, count, size]) => [name, way, fmt(count, 0), bytes(size)]));
    if (t.network) add("Pacotes por tipo", ...packets(t.network.types));
    for (const p of t.network?.players || []) if (p.name && p.types?.length) add(`Pacotes de ${o.alias(p.name)}`, ...packets(p.types));
  }

  const waits = waitsOf(r);
  if (waits.length) add("Caminho no código de cada espera da thread principal", ...waits.flatMap((w) => [`- ${w.owner}, ${KINDS[w.kind][0]}: ${ms(w.total)} em ${fmt(w.count, 0)} vezes`, ...w.stack.map((f) => `  - \`${f}\``)]));
  const memory = r.allocations || {}, total = (list) => list.reduce((a, x) => a + x[1], 0) || 1, allocated = (label, list = []) => tableOf([label, "Alocado (estimativa)", "Parte"], list.map(([name, v]) => [label === "Thread" ? mask(name) : `\`${name}\``, bytes(v), pct(v / total(list), 2)]));
  add("Memória alocada por classe", ...allocated("Classe", memory.byClass));
  add("Memória alocada por thread", ...allocated("Thread", memory.byThread));
  add("Travas entre threads (esperas a partir de 5 ms)", ...tableOf(["Classe da trava", "Vezes", "Total", "Maior"], (r.locks || []).map(([name, count, sum, max]) => [`\`${name}\``, count, ms(sum), ms(max)])));
  add("Todas as coletas de lixo (GC)", ...tableOf(["Quando", "Coletor", "Causa", "Pausa", "Maior pausa", "Duração"], r.gc.map((g) => [dur(g.t), g.name, g.cause, ms(g.pauseMs), ms(g.longestPauseMs), ms(g.durationMs)])));
  add("Segundo a segundo", "t em segundos; msptAvg, msptMax e gcPauseMs em ms; heap em bytes; cpu de 0 a 1 (negativo = não medido).", "", ...tableOf(r.seconds.columns, r.seconds.rows));
  add("O que este texto não tem", `- A árvore de chamadas abaixo de ${pct(TREE_SHARE, 0)} de cada thread, o momento de cada amostra, a duração de cada tick, o caminho dos jogadores, a imagem do mapa e os arquivos ou endereços das esperas. Tudo isso está no arquivo do botão Exportar.`, "- O servidor já grava listas muito longas cortadas: por mundo, as 150 entidades e os 150 blocos mais caros e 4.000 chunks; no total, 300 tarefas, 600 linhas de IA, 200 classes de memória e 100 travas.");
  return out;
}
