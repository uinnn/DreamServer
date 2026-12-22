// Diagnostics: rules over a report -> findings { level: "bad"|"warn"|"info"|"good", title, evidence, fix, link, apply }.
// link = tab with the details; apply = [[setting, value], ...] that the page can change (see tuning.js).
import { moduleFindings } from "./modules.js";
import { timeByOwner } from "./stacks.js";
import { simple } from "./util.js";
import { waitsOf, KINDS } from "./blocking.js";
import { playerCosts } from "./players.js";

const hasTimings = (r) => !!(r.timings && r.timings.sampledTicks);
/** Every chunk of every world with its cost in ms per tick, most expensive first. */
export function hotChunks(r) {
  const t = r.timings, per = (n) => n / 1e6 / Math.max(1, t.sampledTicks), out = [];
  for (const w of t.worlds) for (const [x, z, en, bn, et, bt, types] of w.chunks) out.push({ world: w.name, x, z, ms: per(en + bn), entities: et / t.sampledTicks, blocks: bt / t.sampledTicks, types: types || [] });
  return out.sort((a, b) => b.ms - a.ms);
}

const DAB = [["ai.dab.enabled", true]];
const HOPPER = [["paper-world.hopper.cooldown-when-full", true], ["paper-world.hopper.ignore-occluding-blocks", true], ["paper-world.hopper.disable-move-event", true]];
const SIMULATION = [["world.simulation-distance", 6]];
const REDSTONE = [["paper-world.misc.redstone-implementation", "ALTERNATE_CURRENT"]];
const STANDS = [["paper-world.entities.armor-stands.tick", false], ["paper-world.entities.armor-stands.do-collision-entity-lookups", false]];
const ENTITY_APPLY = { item: [["entities.limits.items-per-chunk", 100]], experience_orb: [["entities.limits.xp-orbs-per-chunk", 50]], armor_stand: STANDS };
const BLOCK_APPLY = { hopper: HOPPER, mob_spawner: [["paper-world.tick-rates.mob-spawner", 2]] };

const col = (r, name) => {
  const i = r.seconds.columns.indexOf(name);
  return r.seconds.rows.map((row) => row[i]);
};
const avg = (a) => (a.length ? a.reduce((x, y) => x + y, 0) / a.length : 0);
const pct = (f) => (f * 100).toFixed(1).replace(".", ",") + "%";
const ms = (v) => (v >= 1000 ? (v / 1000).toFixed(1).replace(".", ",") + " s" : Math.round(v) + " ms");
const mb = (b) => (b / 1048576).toFixed(0) + " MB";

/** Known heavy spots: frame substring -> what it means and how to fix it. */
const HOTSPOTS = [
  { match: "HopperBlockEntity", apply: HOPPER, title: "Hoppers", fix: "Reduza hoppers em cadeia ou desligue hoppers onde não fazem falta (<code>block-entities.hoppers</code> no dream.yml); no Paper, <code>hopper.cooldown-when-full</code> e <code>hopper.disable-move-event</code> ajudam." },
  { match: "PathNavigation", apply: [...DAB, ["paper-world.misc.update-pathfinding-on-block-update", false]], title: "Pathfinding dos mobs", fix: "Muitos mobs procurando caminho. Ative o DAB (<code>ai.dab.enabled</code>) ou reduza mobs por chunk (<code>chunks.entity-per-chunk-save-limit</code> e limites de spawn do Paper)." },
  { match: "GoalSelector", apply: DAB, title: "IA dos mobs (goals)", fix: "Ative o DAB (<code>ai.dab.enabled</code>) ou desligue a IA de mobs decorativos (<code>NoAI</code>); templates rankup/prison já fazem isso." },
  { match: "Entity.move", apply: [["paper-world.collisions.max-entity-collisions", 2]], title: "Movimento e colisão de entidades", fix: "Aglomerados de entidades. Reduza <code>collisions.max-entity-collisions</code> (Paper) e limite farms de mobs." },
  { match: "RedStoneWireBlock", apply: REDSTONE, title: "Redstone", fix: "Circuitos de redstone pesados. Troque o algoritmo em <code>misc.redstone-implementation: alternate-current</code> (Paper)." },
  { match: "LevelLightEngine", title: "Iluminação", fix: "Muita atualização de luz: geração de chunks ou blocos mudando. Pré-gere o mundo e evite farms que trocam blocos sem parar." },
  { match: "NoiseBasedChunkGenerator", title: "Geração de chunks", fix: "Jogadores explorando terreno novo. Pré-gere o mundo (ex.: Chunky) e defina uma world border." },
  { match: "ChunkMap", title: "Carregamento e envio de chunks", fix: "Reduza <code>view-distance</code>/<code>simulation-distance</code> ou limite o envio de chunks (<code>chunk-loading-basic.player-max-chunk-send-rate</code> no Paper)." },
  { match: "ItemEntity", apply: ENTITY_APPLY.item, title: "Itens no chão", fix: "Muitos itens soltos. Diminua o tempo de despawn de itens ou junte itens (<code>merge-radius.item</code> no spigot.yml)." },
  { match: "ExperienceOrb", apply: ENTITY_APPLY.experience_orb, title: "Orbes de experiência", fix: "Aumente o raio de junção de XP (<code>merge-radius.exp</code> no spigot.yml)." },
  { match: "Villager", apply: DAB, title: "Aldeões", fix: "Trading halls grandes pesam. Limite aldeões por chunk ou use o DAB." },
  { match: "BlockEntity", title: "Block entities", fix: "Veja quais tipos tickam e desligue os decorativos com <code>/dream decorate</code> ou pelo template." },
  { match: "ServerGamePacketListenerImpl", title: "Pacotes dos jogadores", fix: "Muito tempo tratando pacotes: jogadores demais, clientes modificados ou plugins pesados em eventos de movimento." },
];

export function diagnose(r) {
  const out = [];
  const t = r.ticks, p = t.percentiles, dur = r.meta.durationMs, sys = r.system;
  const tps = col(r, "tps"), heap = col(r, "heapUsed"), cpuMachine = col(r, "cpuMachine"), cpuProcess = col(r, "cpuProcess");
  const avgMspt = t.avg / 1000;

  // ---- tick health
  if (avgMspt > 50) {
    out.push({ level: "bad", title: "O servidor não acompanha 20 TPS", evidence: `MSPT médio de ${avgMspt.toFixed(1)} ms (limite: 50 ms); TPS médio ${avg(tps).toFixed(2)}.`, fix: "Veja abaixo o que domina a CPU da thread principal e ataque o maior item primeiro.", link: "cpu" });
  } else if (avgMspt > 35) {
    out.push({ level: "warn", title: "Pouca folga no tick", evidence: `MSPT médio de ${avgMspt.toFixed(1)} ms: sobram só ${(50 - avgMspt).toFixed(0)} ms por tick para picos.`, fix: "Qualquer aumento de jogadores ou farms vai derrubar o TPS. Reduza o custo dos itens mais pesados da CPU.", link: "cpu" });
  } else if (p.p99 <= 50000) {
    out.push({ level: "good", title: "Ticks saudáveis", evidence: `MSPT médio de ${avgMspt.toFixed(1)} ms, p95 de ${(p.p95 / 1000).toFixed(1)} ms.`, fix: "" });
  }
  const slow = t.spikes.length;
  if (slow > 0) {
    const share = slow / Math.max(1, t.count);
    out.push({
      level: share > 0.01 || p.max > 1000 ? "bad" : "warn",
      title: `${slow} picos de lag (ticks acima de 50 ms)`,
      evidence: `${pct(share)} dos ticks; o pior levou ${ms(p.max / 1000)}.`,
      fix: "Abra os picos para ver o que a thread principal fazia em cada um.",
      link: "spikes",
    });
  }

  // ---- memory / GC
  const gcPause = r.gc.reduce((a, g) => a + g.pauseMs, 0);
  const longest = r.gc.reduce((a, g) => Math.max(a, g.longestPauseMs), 0);
  if (gcPause / Math.max(1, dur) > 0.05) {
    out.push({ level: "bad", title: "O GC toma muito tempo", evidence: `${pct(gcPause / dur)} do tempo em pausas (${ms(gcPause)} em ${r.gc.length} coletas).`, fix: "Aumente o heap (<code>-Xmx</code>) e use as flags do Aikar (G1) ou ZGC geracional (<code>-XX:+UseZGC</code>) com Java 21+.", link: "memory" });
  }
  if (longest > 200) {
    out.push({ level: "warn", title: "Pausa longa do GC", evidence: `Uma coleta pausou o servidor por ${ms(longest)}.`, fix: "Pausas acima de 200 ms viram lag visível. Com G1, use <code>-XX:MaxGCPauseMillis=130</code>; com heap grande, prefira ZGC geracional.", link: "memory" });
  }
  const peak = Math.max(0, ...heap);
  if (sys.maxHeap && peak / sys.maxHeap > 0.9) {
    out.push({ level: "bad", title: "Heap quase cheio", evidence: `Pico de ${mb(peak)} de ${mb(sys.maxHeap)} (${pct(peak / sys.maxHeap)}).`, fix: "Risco de OutOfMemory e GC constante. Aumente o <code>-Xmx</code> ou procure o que mais aloca/retém memória.", link: "memory" });
  }
  if (sys.memory && sys.maxHeap / sys.memory > 0.85) {
    out.push({ level: "warn", title: "Heap ocupa quase toda a RAM da máquina", evidence: `${mb(sys.maxHeap)} de heap numa máquina com ${mb(sys.memory)}.`, fix: "A JVM usa memória além do heap (threads, código, buffers). Deixe ao menos 1–2 GB livres para o sistema." });
  }
  const allocTotal = r.allocations.byClass.reduce((a, x) => a + x[1], 0);
  const perMinute = allocTotal / Math.max(1, dur / 60000);
  if (r.allocations.byClass.length) {
    const [cls, bytes] = r.allocations.byClass[0];
    if (bytes / Math.max(1, allocTotal) > 0.3 && perMinute > 1024 ** 3) {
      out.push({ level: "info", title: `Alocação concentrada em ${cls.split(".").pop()}`, evidence: `${pct(bytes / allocTotal)} do que foi alocado (≈ ${mb(bytes / Math.max(1, dur / 60000))} por minuto), pela amostragem do JFR.`, fix: "A amostragem de alocação oscila entre sessões: confirme numa sessão mais longa antes de agir. Se repetir, veja na aba Memória quem cria esses objetos.", link: "memory" });
    }
  }

  // ---- flags
  const flags = sys.flags || [];
  const xms = flags.find((f) => f.startsWith("-Xms")), xmx = flags.find((f) => f.startsWith("-Xmx"));
  if (xms && xmx && xms.slice(4) !== xmx.slice(4)) {
    out.push({ level: "info", title: "-Xms diferente de -Xmx", evidence: `${xms} e ${xmx}.`, fix: "Use o mesmo valor nos dois: o heap não precisa crescer durante o jogo e o GC fica mais previsível." });
  }
  if (!flags.some((f) => /UseZGC|UseG1GC|UseShenandoahGC/.test(f)) && !(sys.gc || []).some((g) => /G1|ZGC|Shenandoah/.test(g))) {
    out.push({ level: "warn", title: "Coletor de lixo não recomendado", evidence: `Coletores: ${(sys.gc || []).join(", ") || "desconhecido"}.`, fix: "Use <code>-XX:+UseG1GC</code> (flags do Aikar) ou <code>-XX:+UseZGC</code>." });
  }

  // ---- CPU / machine
  const machine = avg(cpuMachine.filter((v) => v >= 0)), own = avg(cpuProcess.filter((v) => v >= 0));
  if (machine > 0.9) {
    out.push({ level: "bad", title: "A máquina está no limite de CPU", evidence: `CPU total ${pct(machine)}; o servidor usa ${pct(own)}.`, fix: own < machine * 0.6 ? "Outro processo está consumindo a CPU da máquina. Verifique o que mais roda nela." : "Precisa de uma CPU mais rápida ou de reduzir a carga (distâncias, entidades, farms)." });
  }
  const view = r.meta.viewDistance, sim = r.meta.simulationDistance;
  if (sim > 8 && avgMspt > 30) {
    out.push({ level: "warn", title: "Distância de simulação alta", evidence: `simulation-distance ${sim} com MSPT de ${avgMspt.toFixed(1)} ms.`, fix: "Cada ponto a mais simula muito mais chunks. Tente <code>simulation-distance=6</code> e mantenha a <code>view-distance</code> alta.", link: "tick", apply: SIMULATION });
  }
  if (view > 12 && sys.cores <= 4) {
    out.push({ level: "info", title: "Distância de visão alta para poucos núcleos", evidence: `view-distance ${view} com ${sys.cores} núcleos.`, fix: "Enviar e manter chunks custa CPU e rede. Considere <code>view-distance=10</code>." });
  }

  // ---- where the main thread time goes
  const server = r.threads.find((x) => x.name === "Server thread");
  if (server && server.samples > 50) {
    const owners = timeByOwner(r, server).filter((o) => o.plugin);
    for (const o of owners.slice(0, 3)) {
      const share = o.samples / server.samples;
      if (share > 0.05) {
        out.push({ level: share > 0.2 ? "bad" : "warn", title: `O plugin ${o.name} pesa na thread principal`, evidence: `${pct(share)} do tempo de CPU da thread principal.`, fix: "Abra a página do plugin para ver quais eventos ou tarefas dele custam mais; procure uma versão nova ou a configuração que gera esse trabalho.", link: `plugins/${encodeURIComponent(o.name)}` });
      }
    }
    const inclusive = inclusiveByFrame(r, server);
    for (const h of HOTSPOTS) {
      let best = 0;
      for (const [name, samples] of inclusive) if (name.includes(h.match)) best = Math.max(best, samples);
      const share = best / server.samples;
      if (share > 0.15) {
        out.push({ level: share > 0.35 ? "bad" : "warn", title: `${h.title}: ${pct(share)} da thread principal`, evidence: `Código de "${h.match}" aparece em ${pct(share)} das amostras.`, fix: h.fix, link: "cpu", apply: h.apply });
      }
    }
  }

  // ---- exact server timings (phase 3)
  if (hasTimings(r)) {
    const tm = r.timings, base = Math.max(0.001, t.avg / 1000);
    const perTick = (n) => n / 1e6 / Math.max(1, tm.sampledTicks);
    for (const w of tm.worlds) {
      for (const [type, nanos, calls] of w.entityTypes.slice(0, 3)) {
        const v = perTick(nanos), share = v / base;
        if (share > 0.2) out.push({ level: share > 0.4 ? "bad" : "warn", title: `${short(type)}: ${pct(share)} do tick em ${w.name}`, evidence: `${v.toFixed(2).replace(".", ",")} ms por tick com ${Math.round(calls / tm.sampledTicks)} ${short(type)} (${(nanos / Math.max(1, calls) / 1000).toFixed(1).replace(".", ",")} µs cada).`, fix: ENTITY_FIX[short(type)] || "Reduza a quantidade desse tipo (limites por chunk, farms) ou ative o DAB (<code>ai.dab.enabled</code>) para mobs.", link: "entities", apply: ENTITY_APPLY[short(type)] || DAB });
      }
      for (const [type, nanos, calls] of w.blockTypes.slice(0, 2)) {
        const v = perTick(nanos), share = v / base;
        if (share > 0.15) out.push({ level: share > 0.3 ? "bad" : "warn", title: `${short(type)}: ${pct(share)} do tick em ${w.name}`, evidence: `${v.toFixed(2).replace(".", ",")} ms por tick com ${Math.round(calls / tm.sampledTicks)} blocos.`, fix: BLOCK_FIX[short(type)] || "Veja os piores blocos na lista e desligue os decorativos com <code>/dream decorate</code>.", link: "blocks", apply: BLOCK_APPLY[short(type)] });
      }
    }
    const hot = hotChunks(r)[0];
    if (hot && hot.ms / base > 0.15) {
      out.push({ level: hot.ms / base > 0.3 ? "bad" : "warn", title: `Um chunk sozinho pesa ${pct(hot.ms / base)} do tick`, evidence: `Chunk ${hot.x}, ${hot.z} em ${hot.world} (blocos ${hot.x * 16}, ${hot.z * 16}): ${hot.ms.toFixed(2).replace(".", ",")} ms por tick, ${Math.round(hot.entities)} entidades e ${Math.round(hot.blocks)} block entities.${hot.types.length ? ` O que mais pesa: ${hot.types.slice(0, 3).map((x) => short(x[0])).join(", ")}.` : ""}`, fix: "Provavelmente uma farm ou um amontoado de mobs/itens. Vá até lá (o mapa copia o tp) e veja o que tem no chunk.", link: "map" });
    }
    const totals = new Map();
    for (const [plugin, , , , nanos] of tm.listeners) totals.set(plugin, (totals.get(plugin) || 0) + nanos);
    for (const [plugin, , nanos] of tm.tasks) totals.set(plugin, (totals.get(plugin) || 0) + nanos);
    for (const [plugin, nanos] of [...totals.entries()].sort((a, b) => b[1] - a[1]).slice(0, 3)) {
      const share = perTick(nanos) / base;
      if (share > 0.05) {
        const worst = tm.listeners.filter((l) => l[0] === plugin).sort((a, b) => b[4] - a[4])[0];
        out.push({ level: share > 0.15 ? "bad" : "warn", title: `${plugin} usa ${pct(share)} do tick (medição exata)`, evidence: `${perTick(nanos).toFixed(2).replace(".", ",")} ms por tick em eventos e tarefas${worst ? `; o mais caro é ${worst[1]} (${perTick(worst[4]).toFixed(2).replace(".", ",")} ms/tick)` : ""}.`, fix: "Atualize o plugin, revise a configuração dele ligada a esse evento ou procure uma alternativa mais leve.", link: `plugins/${encodeURIComponent(plugin)}` });
      }
    }
    const read = tm.chunkIo.read, parse = tm.chunkIo.parse;
    if (read && read[1] > 20 && read[0] / read[1] > 10e6) {
      out.push({ level: "warn", title: "Leitura de chunks lenta", evidence: `${(read[0] / read[1] / 1e6).toFixed(1).replace(".", ",")} ms em média por chunk lido do disco.`, fix: "Disco lento ou sobrecarregado. Use SSD e considere <code>storage.container: dream</code> e o formato Lucid (STORAGE.md).", link: "chunks" });
    }
    if (parse && parse[1] > 20 && parse[0] / parse[1] > 5e6) {
      out.push({ level: "info", title: "Montar chunks custa caro", evidence: `${(parse[0] / parse[1] / 1e6).toFixed(1).replace(".", ",")} ms em média para montar cada chunk carregado.`, fix: "O formato Lucid (<code>storage.chunk-format: lucid</code>) carrega chunks cerca de 9× mais rápido.", link: "chunks" });
    }
  }

  // ---- mob AI, generation, network, async work
  if (hasTimings(r)) {
    const tm = r.timings, base = Math.max(0.001, t.avg / 1000), num = (v, d = 1) => v.toFixed(d).replace(".", ",");
    if (tm.aiTicks && tm.ai?.length) {
      // path finding runs inside other tasks: not added again
      const cost = (a) => (a[3] + a[5]) / 1e6 / tm.aiTicks, total = tm.ai.filter((a) => a[1] !== "path").reduce((x, a) => x + cost(a), 0);
      if (total / base > 0.2) {
        const [mob, , task] = tm.ai[0];
        out.push({ level: total / base > 0.4 ? "bad" : "warn", title: `A IA dos mobs usa ${pct(total / base)} do tick`, evidence: `${num(total, 2)} ms por tick decidindo e agindo. A tarefa mais cara é ${simple(task)} de ${short(mob)} (${num(cost(tm.ai[0]), 2)} ms).`, fix: "Mobs longe dos jogadores podem pensar menos sem ninguém notar. Se uma farm só concentra os mobs, reduza-a primeiro.", link: "ai", apply: DAB });
      }
    }
    const created = Object.values(tm.newChunkCount || {}).reduce((a, b) => a + b, 0), perMin = created / Math.max(0.1, dur / 60000);
    if (perMin > 200) out.push({ level: perMin > 1500 ? "warn" : "info", title: `${Math.round(created).toLocaleString("pt-BR")} chunks novos gerados`, evidence: `Cerca de ${Math.round(perMin).toLocaleString("pt-BR")} por minuto. Gerar terreno usa muita CPU fora da thread principal, e o chunk pronto ainda passa por ela.`, fix: "Alguém está explorando (veja quem no mapa). Pré-gere o mundo com um plugin como o Chunky e defina uma borda.", link: "chunks" });
    const players = (tm.network?.players || []).filter((x) => x.name && x.seconds > 5);
    const rate = (x) => x.out[1] / x.seconds;
    const total = players.reduce((a, x) => a + rate(x), 0), top = [...players].sort((a, b) => rate(b) - rate(a))[0];
    if (top && rate(top) > 1048576) out.push({ level: rate(top) > 5 * 1048576 ? "warn" : "info", title: `${top.name} recebe ${num(rate(top) / 1048576)} MB por segundo`, evidence: `${players.length > 1 ? `${pct(rate(top) / total)} de todo o envio. ` : ""}O que mais pesa: ${top.types.filter((x) => x[1] === "out").slice(0, 2).map((x) => x[0]).join(", ")} (tamanho antes da compressão).`, fix: "Quase sempre são chunks, de alguém voando ou se teleportando. Reduza a distância de visão se isso for comum.", link: "network", apply: [["world.view-distance", 8]] });
    const flood = [...players].map((x) => [x, x.in[0] / x.seconds]).sort((a, b) => b[1] - a[1])[0];
    if (flood && flood[1] > 150) out.push({ level: "warn", title: `${flood[0].name} envia pacotes demais`, evidence: `${num(flood[1], 0)} pacotes por segundo; um jogador comum manda menos de 60.`, fix: "Pode ser um cliente modificado ou um bot. Confira o jogador e o limite de pacotes do Paper (<code>packet-limiter</code>).", link: "network" });
    const lagged = players.filter((x) => x.ping > 250);
    if (lagged.length) out.push({ level: "info", title: `${lagged.length === 1 ? `${lagged[0].name} está` : `${lagged.length} jogadores estão`} com ping alto`, evidence: lagged.slice(0, 4).map((x) => `${x.name}: ${x.ping} ms`).join(", ") + ".", fix: "Se for só alguns, é a conexão deles. Se for quase todo mundo, é a rede do servidor.", link: "network" });
    const minutes = Math.max(0.1, dur / 60000);
    for (const [plugin, task, nanos, calls, , cpu] of (tm.asyncTasks || []).slice(0, 3)) {
      const cores = cpu / 1e6 / dur;
      if (cores > 0.5) out.push({ level: "warn", title: `${plugin} ocupa ${num(cores)} núcleo em tarefas assíncronas`, evidence: `${simple(task)}: ${num(cpu / 1e9 / minutes)} s de CPU por minuto em ${Math.round(calls / minutes)} execuções.`, fix: "Não trava o tick, mas disputa a CPU com a geração de chunks e o GC. Veja se o plugin permite rodar isso com menos frequência.", link: "plugins" });
      void nanos;
    }
    const snapshot = tm.chunkIo.snapshot;
    if (snapshot && snapshot[0] / 1e6 / Math.max(1, t.count) > 2) out.push({ level: "warn", title: "Salvar chunks pesa no tick", evidence: `${num(snapshot[0] / 1e6 / t.count, 2)} ms por tick copiando chunks para salvar.`, fix: "Espalhe o salvamento por mais ticks.", link: "chunks", apply: [["paper-world.chunks.max-auto-save-chunks-per-tick", 8]] });
  }

  // ---- waits of the main thread, commands, players
  const held = new Map();
  for (const w of waitsOf(r)) { if (!w.plugin) continue; const key = w.plugin + "|" + w.kind, v = held.get(key) || { ...w, total: 0, count: 0, max: 0 }; v.total += w.total; v.count += w.count; v.max = Math.max(v.max, w.max); held.set(key, v); }
  for (const w of [...held.values()].sort((a, b) => b.total - a.total).slice(0, 4)) {
    if (w.max < 10 && w.total / dur < 0.002) continue;
    out.push({ level: w.max > 50 || w.kind === "sleep" ? "bad" : "warn", title: `${w.plugin} faz o tick esperar: ${KINDS[w.kind][0].toLowerCase()}`, evidence: `${ms(w.total)} no total em ${w.count} ${w.count === 1 ? "vez" : "vezes"}; a mais longa segurou o servidor por ${ms(w.max)}.`, fix: KINDS[w.kind][3], link: "waits" });
  }
  if (hasTimings(r)) {
    for (const [name, plugin, nanos, calls, max] of (r.timings.commands || []).filter((c) => c[4] > 50e6 && c[0] !== "dream").slice(0, 2)) out.push({ level: max > 250e6 ? "warn" : "info", title: `O comando /${name} travou um tick`, evidence: `Até ${ms(max / 1e6)} de uma vez${plugin ? `, do plugin ${plugin}` : ""}; ${calls} ${calls === 1 ? "uso" : "usos"}, ${ms(nanos / 1e6)} no total.`, fix: "Se for de uso comum, limite quem pode usar ou procure uma opção mais leve no plugin.", link: "commands" });
    const { players } = playerCosts(r), all = players.reduce((a, p) => a + p.shared, 0), first = players[0];
    if (players.length >= 3 && first.shared > 3 && first.shared / all > 0.5) out.push({ level: "warn", title: `Metade do custo do mundo está em volta de ${first.name}`, evidence: `${first.shared.toFixed(1).replace(".", ",")} ms por tick, com ${Math.round(first.entities)} entidades por perto.`, fix: "Quase sempre é uma farm grande. Veja na aba Jogadores o que há em volta e vá até lá.", link: "players" });
  }

  const order = { bad: 0, warn: 1, info: 2, good: 3 };
  out.push(...moduleFindings(r)); // limits set by the modules of plugins
  return out.sort((a, b) => order[a.level] - order[b.level]);
}

const short = (id) => String(id).replace(/^minecraft:/, "");
const ENTITY_FIX = {
  item: "Itens soltos demais. Reduza o tempo de despawn de itens e aumente <code>merge-radius.item</code> (spigot.yml); procure farms que despejam itens no chão.",
  experience_orb: "Aumente <code>merge-radius.exp</code> no spigot.yml.",
  villager: "Trading halls grandes pesam. Limite aldeões por chunk ou use o DAB (<code>ai.dab.enabled</code>).",
  chicken: "Farms de galinha: limite animais por chunk ou ative o DAB.",
  cow: "Farms de animais: limite por chunk ou ative o DAB.",
  zombie: "Muitos zumbis (farm ou spawner?). Ative o DAB e revise os limites de spawn.",
  armor_stand: "Armor stands decorativas: desligue o tick delas (<code>paper-world.entities.armor-stands.tick: false</code>).",
};
const BLOCK_FIX = {
  hopper: "Hoppers: desligue os parados (<code>block-entities.hoppers</code> no dream.yml) ou use <code>hopper.cooldown-when-full</code> / <code>hopper.disable-move-event</code> do Paper.",
  mob_spawner: "Spawners: muitos spawners ativos perto de jogadores. Limite spawners por área ou reduza o alcance de ativação.",
  furnace: "Fornalhas ativas: farms de fundição grandes. Considere desligar as decorativas com <code>/dream decorate</code>.",
};

/** Highest total (inclusive) samples per frame name. */
function inclusiveByFrame(r, th) {
  const best = new Map();
  for (let i = 1; i < th.frame.length; i++) {
    const name = r.frames[th.frame[i]];
    if ((best.get(name) || 0) < th.total[i]) best.set(name, th.total[i]);
  }
  return best;
}

/** 0 to 100: starts at 100 and loses points for each problem found. */
export function health(findings) {
  const lost = findings.reduce((a, f) => a + (f.level === "bad" ? 18 : f.level === "warn" ? 7 : 0), 0);
  return Math.max(0, 100 - lost);
}

/** Memory report (two counts of live objects and who holds the new ones) -> findings. */
export function diagnoseMemory(r) {
  const m = r.memory, out = [], minutes = Math.max(1, m.minutes), num = (v) => v.toFixed(1).replace(".", ",");
  const held = new Map();
  for (const h of m.holders) if (h.plugin) { const e = held.get(h.plugin) || { samples: 0, first: h }; e.samples += h.samples; held.set(h.plugin, e); }
  for (const [plugin, { samples, first }] of held) {
    const field = [...first.chain].reverse().find((c) => !/^(\[|java\.|jdk\.|io\.papermc|org\.bukkit)/.test(c)) || first.chain[0] || first.type;
    const row = m.byPlugin[plugin], growing = row && row[2] > row[0] * 1.02 && row[2] - row[0] > 100;
    out.push({ level: growing ? "bad" : "warn", title: `${plugin} guarda objetos novos${growing ? " e só cresce" : ""}`,
      evidence: `${samples} ${samples === 1 ? "amostra" : "amostras"} de objetos criados durante a análise ainda presos em ${field}.${growing ? ` O plugin passou de ${row[0].toLocaleString("pt-BR")} para ${row[2].toLocaleString("pt-BR")} objetos em ${minutes} min.` : ""}`,
      fix: growing ? "É o comportamento de um vazamento. Repita com uma análise mais longa; se continuar crescendo, atualize o plugin ou mande o caminho mostrado abaixo ao autor." : "Pode ser normal (cache, jogador que acabou de entrar). Repita com mais minutos: um cache para de crescer, um vazamento não." });
  }
  for (const [plugin, [i0, , i1]] of Object.entries(m.byPlugin)) {
    if (held.has(plugin) || i1 - i0 < 1000 || i1 < i0 * 1.1) continue;
    out.push({ level: "warn", title: `${plugin} criou ${(i1 - i0).toLocaleString("pt-BR")} objetos que continuam vivos`, evidence: `De ${i0.toLocaleString("pt-BR")} para ${i1.toLocaleString("pt-BR")} objetos em ${minutes} min.`, fix: "Repita com uma análise mais longa para ver se continua subindo." });
  }
  const growth = m.total[3] - m.total[1];
  out.push(growth > 0.05 * r.system.maxHeap ? { level: "warn", title: `A memória viva cresceu ${mb(growth)} em ${minutes} min`, evidence: `De ${mb(m.total[1])} para ${mb(m.total[3])}, já sem o lixo.`, fix: "Compare com o que aconteceu no período: jogadores entrando e chunks carregando também crescem. Veja as classes que mais cresceram." }
    : { level: "good", title: "A memória viva ficou estável", evidence: `De ${mb(m.total[1])} para ${mb(m.total[3])} em ${minutes} min, já sem o lixo.`, fix: "" });
  if (m.total[3] > 0.8 * r.system.maxHeap) out.push({ level: "bad", title: "Quase toda a memória está ocupada de verdade", evidence: `${mb(m.total[3])} vivos de ${mb(r.system.maxHeap)}, mesmo depois da limpeza (${num((m.total[3] / r.system.maxHeap) * 100)}%).`, fix: "O GC vai trabalhar sem parar. Aumente o <code>-Xmx</code> ou reduza o que ocupa mais." });
  const order = { bad: 0, warn: 1, info: 2, good: 3 };
  return out.sort((a, b) => order[a.level] - order[b.level]);
}
