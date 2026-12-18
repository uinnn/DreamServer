// What server code does, in plain words: subjects (spawn, collision, redstone...) and explanations of methods.
import { childrenOf, ownerResolver, LIBRARIES } from "./stacks.js";

const AREAS = { entities: ["Entidades", "--c2"], world: ["Mundo e chunks", "--c4"], blocks: ["Blocos", "--c3"], players: ["Jogadores e rede", "--c1"], plugins: ["Plugins", "--c6"], server: ["Servidor", "--c8"] };
export const area = (id) => AREAS[id];

const DAB = [["ai.dab.enabled", true]], SIM = [["world.simulation-distance", 6]];
/**
 * id, area, name, test (against "package.Class.method"), what it is, how to reduce, settings that help.
 * The deepest call of a stack that matches decides the subject, so "collision inside a zombie's tick" is collision.
 */
const SUBJECTS = [
  ["profiler", "server", "O próprio profiler", /com\.dreamserver\.profiler\./, "As medições desta gravação.", "Some quando a gravação para."],
  ["spawn", "world", "Spawn de mobs", /NaturalSpawner|LocalMobCapCalculator|PhantomSpawner|PatrolSpawner|CatSpawner|VillageSiege|WanderingTraderSpawner|tickSpawningChunk|tickCustomSpawners/, "O servidor sorteia lugares em volta dos jogadores e verifica, um por um, se algum mob pode nascer ali.", "Diminua os limites de spawn ou faça as tentativas mais espaçadas. Menos distância de simulação também reduz os chunks sorteados.", [["world.ticks-per-spawn.monsters", 4], ...SIM]],
  ["random", "world", "Crescimento de plantas e blocos", /\.randomTick|optimiseRandomTick/, "Blocos sorteados a cada tick para crescer, derreter, espalhar ou apodrecer: plantações, grama, folhas, gelo, cobre.", "Depende da regra random_tick_speed e da distância de simulação. Desligue no dream.yml o que o servidor não usa (block-ticks).", SIM],
  ["light", "world", "Iluminação", /LightEngine|starlight/i, "Recalcular a luz quando blocos mudam ou chunks novos aparecem.", "Pré-gere o mundo e evite máquinas que trocam blocos que brilham ou tapam a luz sem parar."],
  ["worldgen", "world", "Gerar terreno novo", /ChunkStep\.apply|ChunkStatusTasks|NoiseBasedChunkGenerator\.(doFill|fillFromNoise|buildSurface|applyCarvers|createBiomes)|applyBiomeDecoration|createStructures|ChunkUpgradeGenericStatusTask/, "Criar pela primeira vez os chunks que um jogador alcança.", "Pré-gere o mundo com um plugin como o Chunky e defina uma borda."],
  ["save", "world", "Salvar o mundo", /SerializableChunkData|autoSave|saveIncrementally|saveChunk|RegionFile|DreamRegion|LucidChunks|PlayerDataStorage|saveAllChunks/, "Copiar, comprimir e gravar chunks e jogadores no disco.", "Espalhe o salvamento automático por mais ticks.", [["paper-world.chunks.max-auto-save-chunks-per-tick", 8]]],
  ["send", "world", "Enviar chunks aos jogadores", /RegionizedPlayerChunkLoader|PlayerChunkSender|ClientboundLevelChunk|chunkPacketBlockController/, "Escolher e enviar o terreno que cada jogador enxerga.", "Reduza a distância de visão.", [["world.view-distance", 8]]],
  ["chunks", "world", "Carregar e descarregar chunks", /ChunkHolderManager|ChunkTaskScheduler|NewChunkHolder|processUnloads|ChunkMap\.(tick|process)|ChunkLoadTask|ChunkFullTask|DistanceManager/, "Trazer chunks do disco para a memória e soltar os que ninguém usa.", "Vem de jogadores se movendo rápido ou teleportando. Reduza as distâncias ou a velocidade de elytra.", [["world.view-distance", 8]]],
  ["explosion", "blocks", "Explosões", /Explosion/, "Calcular o alcance, o dano e os blocos destruídos.", "Reaproveitar cálculos ajuda quando muitas TNTs explodem juntas.", [["paper-world.environment.optimize-explosions", true]]],
  ["hopper", "blocks", "Funis", /HopperBlockEntity|MinecartHopper/, "Cada funil procura itens acima e tenta empurrar para o destino, várias vezes por segundo.", "Troque filas longas de funis por água ou carrinhos, e tampe funis que só transportam.", [["paper-world.hopper.cooldown-when-full", true], ["paper-world.hopper.ignore-occluding-blocks", true], ["paper-world.hopper.disable-move-event", true]]],
  ["spawner", "blocks", "Spawners", /SpawnerBlockEntity|BaseSpawner|TrialSpawner/, "Spawners perto de jogadores tentando criar mobs.", "Faça-os rodar com menos frequência.", [["paper-world.tick-rates.mob-spawner", 2]]],
  ["furnace", "blocks", "Fornalhas", /FurnaceBlockEntity|CampfireBlockEntity|BrewingStandBlockEntity/, "Fornalhas, fogueiras e suportes de poção trabalhando.", "Paredões de fornalhas pesam. Marque as decorativas com /dream decorate."],
  ["redstone", "blocks", "Redstone e pistões", /RedStone|Redstone|redstone|alternate\.current|alternatecurrent|PistonBase|PistonMoving|ObserverBlock|RepeaterBlock|ComparatorBlock|DiodeBlock/, "Propagar sinais e mover blocos com pistões.", "Um algoritmo melhor faz o mesmo com muito menos atualizações. Procure relógios que nunca param.", [["paper-world.misc.redstone-implementation", "ALTERNATE_CURRENT"]]],
  ["fluid", "blocks", "Água e lava", /FlowingFluid|LiquidBlock|WaterFluid|LavaFluid|FluidState\.tick|ServerLevel\.tickFluid/, "Água e lava escorrendo e se espalhando.", "Procure cachoeiras ou lava sem contenção. Servidores sem sobrevivência podem desligar block-physics.water-flow."],
  ["scheduled", "blocks", "Blocos agendados", /LevelTicks|ServerLevel\.tickBlock|FallingBlock/, "Blocos que pediram para agir daqui a alguns ticks: areia caindo, folhas, botões.", "Veja no mapa onde isso se concentra; costuma ser uma máquina."],
  ["blockentity", "blocks", "Outros blocos com função", /BlockEntity\w*\.(serverTick|tick)|tickBlockEntities|TickingBlockEntity/, "Baús, sinos, colmeias, faróis e outros blocos que rodam a cada tick.", "Abra a aba Blocos com função para ver quais. Marque os decorativos com /dream decorate."],
  ["setblock", "blocks", "Blocos sendo trocados", /Level\.(setBlock|notifyAndUpdatePhysics|sendBlockUpdated)|NeighborUpdater|neighborChanged|updateNeighbou?r/, "Colocar ou tirar um bloco e avisar os vizinhos e os mobs.", "Comandos de preenchimento, farms e plugins de edição são as causas mais comuns. Mobs perto refazem o caminho a cada bloco.", [["paper-world.misc.update-pathfinding-on-block-update", false]]],
  ["path", "entities", "Mobs procurando caminho", /PathFinder|PathNavigation|NodeEvaluator|\.pathfinder\./, "Achar por onde andar até um destino, testando bloco por bloco.", "Mobs presos que querem sair procuram sem parar. Reduza mobs em lugares apertados.", [["paper-world.misc.update-pathfinding-on-block-update", false], ...DAB]],
  ["ai", "entities", "IA dos mobs", /GoalSelector|WrappedGoal|\.ai\.(goal|behavior|sensing|control|village)\.|\.ai\.Brain\.|serverAiStep|customServerAiStep|AiStep$/, "Mobs decidindo o que fazer: seguir, atacar, passear, olhar.", "Mobs longe dos jogadores podem pensar menos sem ninguém notar. Veja a aba IA dos mobs.", DAB],
  ["push", "entities", "Entidades se empurrando", /pushEntities|getPushableEntities|Entity\.push\b/, "Mobs encostados uns nos outros calculando o empurrão.", "Cresce muito rápido em amontoados. Reduza as colisões por entidade ou divida a farm.", [["paper-world.collisions.max-entity-collisions", 2]]],
  ["items", "entities", "Itens e XP no chão", /ItemEntity\.|ExperienceOrb\./, "Itens e orbes soltos caindo, se juntando e contando o tempo para sumir.", "Recolha os itens das farms. Um limite por chunk segura os piores casos.", [["entities.limits.items-per-chunk", 100]]],
  ["touch", "entities", "Entidades tocando blocos", /applyEffectsFromBlocks|checkInsideBlocks|updateFluid|FluidInteraction|isInLava|isInWater|updateInWater/, "Verificar se cada entidade está na água, na lava, no fogo, em portais ou em teias.", "Depende só da quantidade de entidades. Reduza o número delas."],
  ["collision", "entities", "Movimento e colisão", /Entity\.(move|collide\w*|setPos|maybeBackOff\w*)$|LivingEntity\.(travel\w*|handleRelative\w*)|CollisionUtil|VoxelShape|\.shapes\.|noCollision/, "Mover cada entidade e conferir se ela bate em blocos ou em outras.", "Amontoados e terrenos cheios de degraus custam mais. Reduza mobs por lugar.", [["paper-world.collisions.max-entity-collisions", 2]]],
  ["tracker", "entities", "Mostrar entidades aos jogadores", /ServerEntity\.|TrackedEntity|newTrackerTick|EntityTracker/, "Avisar cada jogador sobre o movimento das entidades perto dele.", "Muitos jogadores juntos de muitas entidades. Reduza o alcance de rastreio no spigot.yml (entity-tracking-range)."],
  ["despawn", "entities", "Sumiço de mobs", /checkDespawn|ActivationRange/, "Conferir se cada mob está longe o bastante para sumir ou descansar.", "Depende da quantidade de mobs."],
  ["status", "entities", "Vida, efeitos e equipamentos", /tickEffects|detectEquipmentUpdates|AttributeMap|AttributeInstance|LivingEntity\.baseTick|Entity\.baseTick|tickDeath/, "Efeitos de poção, armaduras, fogo, afogamento e atributos de cada ser vivo.", "Depende da quantidade de mobs."],
  ["player", "players", "Rotina dos jogadores", /ServerPlayer\.|PlayerList\.tick|FoodData/, "Fome, inventário, conquistas e estado de cada jogador.", "Cresce com o número de jogadores."],
  ["entity", "entities", "Rotina básica das entidades", /EntityTickList|tickNonPassenger|tickPassenger|world\.entity\.[\w.$]+\.(tick|inactiveTick|postTick|commonTick|aiStep)$/, "O que toda entidade faz a cada tick, além de pensar e se mover.", "Menos entidades é o que resolve. Veja a aba Entidades."],
  ["commands", "players", "Comandos", /Commands\.perform|CommandDispatcher|brigadier|ServerFunctionManager|\.commands\./, "Comandos de jogadores, do console, de blocos de comando e de datapacks.", "Procure blocos de comando em repetição e datapacks que rodam a cada tick."],
  ["packets", "players", "Pacotes dos jogadores", /ServerGamePacketListenerImpl|PacketProcessor|PacketUtils|ServerCommonPacketListenerImpl|\.network\.|io\.netty\./, "Tratar o que os jogadores mandam (andar, clicar, quebrar) e preparar o que recebem.", "Veja na aba Rede se alguém manda pacotes demais."],
  ["events", "server", "Avisar os plugins", /PaperEventManager|RegisteredListener|CraftEventFactory|\.callEvent$/, "Criar eventos e entregá-los aos plugins.", "O custo maior costuma ser do plugin que escuta. Veja a aba Plugins."],
  ["tasks", "server", "Tarefas agendadas", /CraftScheduler|threadedregions\.scheduler/, "Rodar as tarefas que plugins marcaram.", "Veja a aba Plugins."],
  ["spark", "server", "spark (outro profiler)", /me\.lucko\.spark/, "O profiler que já vem com o Paper, medindo em segundo plano.", "Costuma ser pequeno. Pode ser desligado no Paper (spark.enabled)."],
  ["idle", "server", "Esperando o próximo tick", /waitUntilNextTick|managedBlock|waitForTasks|LockSupport\.park|Object\.wait/, "Tempo livre: o tick acabou antes da hora.", "É bom sinal."],
  ["loop", "server", "Coordenar o tick", /MinecraftServer\.|DedicatedServer\.|ServerLevel\.tick$|ServerChunkCache\.tick/, "O laço principal chamando cada parte do servidor.", "Não há o que reduzir aqui."],
].map(([id, areaId, name, test, what, reduce, apply]) => ({ id, area: areaId, name, test, what, reduce, apply }));
const OTHER = { id: "other", area: "server", name: "Outros", what: "Código que não se encaixa nos outros assuntos.", reduce: "Clique nos métodos para ver quem os chama." };

const OWN = { id: "own", area: "plugins", name: "Código do próprio plugin", what: "O que o plugin fez sozinho, sem pedir nada ao servidor.", reduce: "Só o autor pode melhorar isto. Mande a ele a árvore de chamadas." };

/** Methods that show up often, explained one by one. First match wins. */
const METHODS = [
  [/NaturalSpawner\.spawnCategoryForChunk/, "Escolhe um ponto do chunk e tenta criar um grupo de mobs de uma categoria (monstros, animais, peixes)."],
  [/NaturalSpawner\.spawnCategoryForPosition/, "Testa vários pontos em volta do sorteado para ver onde o mob cabe."],
  [/NaturalSpawner\.(getRandomSpawnMobAt|mobsAt)|ChunkGenerator\.getMobsAt/, "Descobre quais mobs podem nascer naquele bioma ou estrutura."],
  [/StructureManager\.structureHasPieceAt|StructureManager/, "Verifica se um ponto está dentro de uma estrutura (fortaleza, templo), porque lá nascem mobs diferentes."],
  [/NaturalSpawner\.createState|collectSpawningChunks/, "Conta os mobs e os chunks em volta dos jogadores antes de decidir se nascem mais."],
  [/BlockState(Base)?\.randomTick/, "Dá a um bloco sorteado a chance de mudar: crescer, espalhar, derreter."],
  [/optimiseRandomTick/, "Sorteia os blocos de cada chunk que podem crescer ou mudar neste tick."],
  [/Entity\.move$/, "Move a entidade e para quando ela encontra um bloco."],
  [/Entity\.collide/, "Calcula até onde a entidade pode ir sem atravessar blocos."],
  [/pushEntities/, "Acha as entidades encostadas e calcula o empurrão entre elas."],
  [/LivingEntity\.travel/, "Aplica gravidade, atrito e velocidade ao andar, nadar ou cair."],
  [/LivingEntity\.aiStep|Mob\.aiStep|Monster\.aiStep/, "O passo principal de um mob: pensar, andar, empurrar e pegar itens."],
  [/Mob\.serverAiStep/, "Roda a IA do mob: sentidos, alvos, objetivos, caminho e controles."],
  [/GoalSelector\.tick/, "Passa pela lista de objetivos do mob, para os que não valem mais e começa os que podem rodar."],
  [/NearestAttackableTargetGoal/, "Procura por perto alguém para atacar."],
  [/Brain\.tick/, "IA mais nova (aldeões, piglins, axolotes): memórias, sentidos e comportamentos."],
  [/PathFinder\.findPath/, "Procura um caminho, testando blocos até chegar ao destino ou desistir."],
  [/NodeEvaluator/, "Decide se um mob pode pisar em cada bloco do caminho."],
  [/applyEffectsFromBlocks|checkInsideBlocks/, "Verifica os blocos que a entidade toca: fogo, cacto, portal, placa de pressão."],
  [/updateFluid|FluidInteraction/, "Verifica se a entidade está na água ou na lava e quanto ela é empurrada."],
  [/ItemEntity\.mergeWithNeighbours/, "Procura itens iguais por perto para juntar numa pilha só."],
  [/ItemEntity\.tick/, "Faz um item no chão cair, boiar, juntar e envelhecer."],
  [/HopperBlockEntity\.suckInItems/, "O funil procura itens no baú acima ou soltos sobre ele."],
  [/HopperBlockEntity\.ejectItems/, "O funil tenta colocar um item no bloco para onde aponta."],
  [/HopperBlockEntity/, "Funil movendo itens."],
  [/LevelChunk\$.*TickingBlockEntity/, "Chama o próximo bloco com função (funil, fornalha, spawner) da lista."],
  [/Level\.tickBlockEntities/, "Percorre todos os blocos com função que estão carregados."],
  [/getWorldBorder/, "Consulta a borda do mundo, para não agir fora dela."],
  [/SavedDataStorage/, "Busca dados guardados do mundo (borda, mapas, placar) pelo nome."],
  [/ChunkEntitySlices|EntityLookup|\.getEntities/, "Procura entidades dentro de uma área. Muito usado por empurrões, IA e funis."],
  [/getBlockState|getChunk(IfLoaded|Now|AtIfLoaded)?$|PalettedContainer/, "Lê um bloco do mundo. É rápido; muito tempo aqui quer dizer que alguém lê blocos demais."],
  [/Level\.setBlock/, "Troca um bloco e avisa os vizinhos, a luz e os jogadores."],
  [/sendBlockUpdated/, "Avisa jogadores e mobs que um bloco mudou; cada mob perto decide se refaz o caminho."],
  [/shouldRecomputePath/, "Um mob verifica se o bloco que mudou atrapalha o caminho dele."],
  [/EntityTickList\.forEach/, "Percorre a lista de entidades do mundo para rodar cada uma."],
  [/ServerLevel\.tick$/, "Roda um mundo inteiro: tempo, spawn, chunks, entidades e blocos."],
  [/ServerChunkCache\.tickChunks/, "Passa pelos chunks perto dos jogadores para spawn e crescimento."],
  [/MinecraftServer\.(runServer|tickServer|tickChildren|processPackets)/, "Laço principal do servidor. Quase tudo acontece dentro dele."],
  [/checkDespawn/, "Vê se o mob está longe demais dos jogadores e deve sumir."],
  [/ActivationRange/, "Decide se uma entidade longe dos jogadores pode descansar neste tick."],
  [/detectEquipmentUpdates/, "Compara armadura e itens na mão com o tick anterior para avisar os jogadores."],
  [/ServerEntity\.sendChanges/, "Monta o aviso de posição e rotação de uma entidade para quem está vendo."],
  [/RegularImmutableMap|ImmutableMap/, "Busca numa tabela fixa, como a das propriedades de um bloco."],
  [/ThreadLocal/, "Busca um valor guardado para a thread atual, como o profiler interno do jogo."],
  [/hashCode/i, "Calcula o código usado para achar algo numa tabela. Muito tempo aqui quer dizer que uma tabela é consultada vezes demais."],
  [/\.(HashMap|ConcurrentHashMap|\w*HashTable|\w*OpenHashMap|\w*OpenHashSet|ReferenceOpenHashSet)\.|contains(Key)?$/, "Procura algo numa tabela. Cada busca é barata; o custo vem da quantidade."],
  [/ArrayList|Iterator|\.forEach$/, "Percorre uma lista."],
  [/Math\.|Mth\.|\.sqrt|\.floor/, "Conta matemática simples, repetida muitas vezes."],
];

const subjects = new Map();
/** Subject of one frame by itself, or null when it says nothing (library code, small helpers). */
function subjectOf(name) {
  let s = subjects.get(name);
  if (s === undefined) subjects.set(name, (s = SUBJECTS.find((x) => x.test.test(name)) || null));
  return s;
}

export function describe(name, owner) {
  const own = METHODS.find(([test]) => test.test(name)), subject = subjectOf(name);
  if (own) return own[1];
  if (owner.plugin) return `Código do plugin ${owner.name}. Só o autor sabe os detalhes, mas o nome do método costuma dar uma pista.`;
  if (LIBRARIES.has(owner.name)) return "Ferramenta geral da linguagem ou de uma biblioteca. O que importa é quem a chama tantas vezes.";
  if (subject && subject.id !== "loop") return `Faz parte de “${subject.name}”. ${subject.what}`;
  return "Parte interna do servidor, sem explicação própria aqui. Veja quem chama para entender o motivo.";
}

/**
 * CPU time by subject: areas -> subjects -> methods. A sample whose stack passes through a plugin belongs to that
 * plugin. Returns the structure bars.js draws; methods carry their frame index.
 */
export function bySubject(report, thread) {
  const owner = ownerResolver(report), kids = childrenOf(thread), areas = new Map(), stack = [[0, null, null]];
  while (stack.length) {
    const [node, plugin, subject] = stack.pop();
    let p = plugin, s = subject, own = false;
    if (node) {
      const o = owner(thread.frame[node]), name = report.frames[thread.frame[node]] || "";
      if (thread.plugin) { // one plugin: only what happens from its code down counts, by subject
        if (o.name === thread.plugin) { s = null; own = true; }
      } else if (o.plugin) p = o.name;
      const found = own ? null : subjectOf(name);
      // the general routines never take over from something more specific that is already known
      if (found && !(s && ["loop", "entity"].includes(found.id) && s.id !== "loop")) s = found;
      if (thread.self[node]) {
        const it = s || (thread.plugin ? OWN : OTHER), a = p ? "plugins" : it.area, key = p || it.id;
        if (!areas.has(a)) areas.set(a, new Map());
        const list = areas.get(a);
        if (!list.has(key)) list.set(key, { subject: p ? { id: "plugin", name: p, what: `Tudo o que o plugin ${p} fez ou pediu ao servidor.`, reduce: "Atualize o plugin, revise as configurações dele ou mande este caminho ao autor." } : it, value: 0, methods: new Map() });
        const e = list.get(key);
        e.value += thread.self[node];
        e.methods.set(thread.frame[node], (e.methods.get(thread.frame[node]) || 0) + thread.self[node]);
      }
    }
    for (const k of kids[node]) stack.push([k, p, s]);
  }
  return [...areas].map(([id, list]) => ({ id, name: AREAS[id][0], color: AREAS[id][1], value: [...list.values()].reduce((a, e) => a + e.value, 0), subjects: [...list.values()].sort((a, b) => b.value - a.value) })).sort((a, b) => b.value - a.value);
}

/** Everything the explanation panel shows about one method. */
export function methodFacts(report, thread, frame) {
  const owner = ownerResolver(report), callers = new Map(), plugins = new Map(), subjectsHere = new Map();
  let total = 0, self = 0;
  for (let i = 1; i < thread.frame.length; i++) {
    if (thread.frame[i] !== frame) continue;
    self += thread.self[i];
    let nested = false, caller = 0, plugin = null, subject = null;
    for (let p = thread.parent[i]; p > 0; p = thread.parent[p]) {
      if (thread.frame[p] === frame) nested = true; // recursion: the outer call already counts this time
      const o = owner(thread.frame[p]), name = report.frames[thread.frame[p]] || "";
      if (!caller && !LIBRARIES.has(o.name) && !name.startsWith("0x")) caller = p;
      if (!plugin && o.plugin) plugin = o.name;
      if (!subject) { const s = subjectOf(name); if (s && s.id !== "loop") subject = s; }
    }
    if (nested) continue;
    total += thread.total[i];
    const add = (map, key) => { if (key) map.set(key, (map.get(key) || 0) + thread.total[i]); };
    add(callers, caller ? thread.frame[caller] : 0); add(plugins, plugin); add(subjectsHere, subject);
  }
  const sorted = (map) => [...map].sort((a, b) => b[1] - a[1]), name = report.frames[frame] || "", own = subjectOf(name);
  return { name, owner: owner(frame), total, self, all: Math.max(1, thread.base || thread.total[0]), callers: sorted(callers).slice(0, 6), plugins: sorted(plugins), subject: own && own.id !== "loop" ? own : sorted(subjectsHere)[0]?.[0] || own || OTHER };
}
