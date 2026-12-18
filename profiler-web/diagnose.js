// Diagnostics: rules over a report -> findings { level: "bad"|"warn"|"info"|"good", title, evidence, fix, link }.
import { timeByOwner } from "./flame.js";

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
  { match: "HopperBlockEntity", title: "Hoppers", fix: "Reduza hoppers em cadeia ou desligue hoppers onde não fazem falta (<code>block-entities.hoppers</code> no dream.yml); no Paper, <code>hopper.cooldown-when-full</code> e <code>hopper.disable-move-event</code> ajudam." },
  { match: "PathNavigation", title: "Pathfinding dos mobs", fix: "Muitos mobs procurando caminho. Ative o DAB (<code>ai.dab.enabled</code>) ou reduza mobs por chunk (<code>chunks.entity-per-chunk-save-limit</code> e limites de spawn do Paper)." },
  { match: "GoalSelector", title: "IA dos mobs (goals)", fix: "Ative o DAB (<code>ai.dab.enabled</code>) ou desligue a IA de mobs decorativos (<code>NoAI</code>); templates rankup/prison já fazem isso." },
  { match: "Entity.move", title: "Movimento e colisão de entidades", fix: "Aglomerados de entidades. Reduza <code>collisions.max-entity-collisions</code> (Paper) e limite farms de mobs." },
  { match: "RedStoneWireBlock", title: "Redstone", fix: "Circuitos de redstone pesados. Troque o algoritmo em <code>misc.redstone-implementation: alternate-current</code> (Paper)." },
  { match: "LevelLightEngine", title: "Iluminação", fix: "Muita atualização de luz: geração de chunks ou blocos mudando. Pré-gere o mundo e evite farms que trocam blocos sem parar." },
  { match: "NoiseBasedChunkGenerator", title: "Geração de chunks", fix: "Jogadores explorando terreno novo. Pré-gere o mundo (ex.: Chunky) e defina uma world border." },
  { match: "ChunkMap", title: "Carregamento e envio de chunks", fix: "Reduza <code>view-distance</code>/<code>simulation-distance</code> ou limite o envio de chunks (<code>chunk-loading-basic.player-max-chunk-send-rate</code> no Paper)." },
  { match: "ItemEntity", title: "Itens no chão", fix: "Muitos itens soltos. Diminua o tempo de despawn de itens ou junte itens (<code>merge-radius.item</code> no spigot.yml)." },
  { match: "ExperienceOrb", title: "Orbes de experiência", fix: "Aumente o raio de junção de XP (<code>merge-radius.exp</code> no spigot.yml)." },
  { match: "Villager", title: "Aldeões", fix: "Trading halls grandes pesam. Limite aldeões por chunk ou use o DAB." },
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
    out.push({ level: "bad", title: "O GC toma muito tempo", evidence: `${pct(gcPause / dur)} do tempo em pausas (${ms(gcPause)} em ${r.gc.length} coletas).`, fix: "Aumente o heap (<code>-Xmx</code>) e use as flags do Aikar (G1) ou ZGC geracional (<code>-XX:+UseZGC</code>) com Java 21+.", link: "gc" });
  }
  if (longest > 200) {
    out.push({ level: "warn", title: "Pausa longa do GC", evidence: `Uma coleta pausou o servidor por ${ms(longest)}.`, fix: "Pausas acima de 200 ms viram lag visível. Com G1, use <code>-XX:MaxGCPauseMillis=130</code>; com heap grande, prefira ZGC geracional.", link: "gc" });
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
      out.push({ level: "warn", title: `Alocação concentrada em ${cls.split(".").pop()}`, evidence: `${pct(bytes / allocTotal)} de tudo que foi alocado (≈ ${mb(bytes / Math.max(1, dur / 60000))} por minuto).`, fix: "Muito lixo de uma classe só força o GC a trabalhar. Procure no flame graph quem cria esses objetos.", link: "memory" });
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
    out.push({ level: "warn", title: "Distância de simulação alta", evidence: `simulation-distance ${sim} com MSPT de ${avgMspt.toFixed(1)} ms.`, fix: "Cada ponto a mais simula muito mais chunks. Tente <code>simulation-distance=6</code> e mantenha a <code>view-distance</code> alta." });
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
        out.push({ level: share > 0.2 ? "bad" : "warn", title: `O plugin ${o.name} pesa na thread principal`, evidence: `${pct(share)} do tempo de CPU da thread principal.`, fix: "Veja no flame graph (busque pelo nome do plugin) quais eventos ou tarefas dele custam mais; procure uma versão nova ou a configuração que gera esse trabalho.", link: "cpu" });
      }
    }
    const inclusive = inclusiveByFrame(r, server);
    for (const h of HOTSPOTS) {
      let best = 0;
      for (const [name, samples] of inclusive) if (name.includes(h.match)) best = Math.max(best, samples);
      const share = best / server.samples;
      if (share > 0.15) {
        out.push({ level: share > 0.35 ? "bad" : "warn", title: `${h.title}: ${pct(share)} da thread principal`, evidence: `Código de "${h.match}" aparece em ${pct(share)} das amostras.`, fix: h.fix, link: "cpu" });
      }
    }
  }

  const order = { bad: 0, warn: 1, info: 2, good: 3 };
  return out.sort((a, b) => order[a.level] - order[b.level]);
}

/** Highest total (inclusive) samples per frame name. */
function inclusiveByFrame(r, th) {
  const best = new Map();
  for (let i = 1; i < th.frame.length; i++) {
    const name = r.frames[th.frame[i]];
    if ((best.get(name) || 0) < th.total[i]) best.set(name, th.total[i]);
  }
  return best;
}
