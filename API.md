# API do DreamServer para plugins

Fica dentro da `paper-api` do DreamServer, em `com.dreamserver.api`. É experimental: nomes ainda podem mudar. Use na thread principal.
Um plugin que usa esta API não roda no Paper comum. Para saber onde está rodando:
```kotlin
val isDream = runCatching { Class.forName("com.dreamserver.api.Dream") }.isSuccess
```
Modelos, áreas e mundos em memória: ver [MODELS.md](MODELS.md).

# Dados em qualquer bloco

Guarda informações em uma pedra, um minério, qualquer bloco, e não só em baús e placas.

## Começando
```kotlin
// uma vez, em uma constante
val OWNER = DataTypes.key("meuplugin:dono", DataTypes.UUID)
val LEVEL = DataTypes.key("meuplugin:nivel", DataTypes.INTEGER)

val data = DreamBlock.of(block)
data[OWNER] = player.uniqueId          // guardar
val owner = data[OWNER]                // ler (null se não houver)
val level = data.get(LEVEL, 1)         // ler com um padrão
data.update(LEVEL, 1) { it + 1 }       // mudar e receber o novo valor
data.remove(LEVEL)                     // tirar e receber o que havia
data.has(OWNER); data.isEmpty; data.clear()
```
Em Java: `DreamBlock.of(block).set(OWNER, id)` e `DreamBlock.of(block).get(OWNER)`.

A chave é a mesma `PersistentDataKey` do Paper, então serve também para itens, entidades e chunks:
```kotlin
item.editPersistentDataContainer { it.set(OWNER, player.uniqueId) }
entity.persistentDataContainer.get(OWNER)
```

## Guardar um objeto inteiro
```kotlin
data class Machine(
    val owner: UUID,
    val level: Int = 1,
    val energy: Double = 50.0,
    val storage: List<ItemStack> = listOf(),
    val upgrades: Map<String, Int> = mapOf(),
)
val MACHINE = DataTypes.key("meuplugin:maquina", DataTypes.`object`(Machine::class.java))

DreamBlock.of(block)[MACHINE] = Machine(player.uniqueId)
DreamBlock.of(block)[MACHINE]?.let { machine ->
    DreamBlock.of(block)[MACHINE] = machine.copy(energy = machine.energy - 5)
}
```
Servem `data class` do Kotlin e `record` do Java, com números, booleanos, textos, `UUID`, `ItemStack`, `Component`, `Location`, enums,
listas, mapas com texto na chave, e outras classes desse tipo dentro.

**Mudou a classe? O que já estava salvo continua valendo:**

| Você | O que acontece |
|---|---|
| criou um campo | recebe o valor padrão do Kotlin; em Java, 0, false, null ou lista vazia |
| apagou um campo | é ignorado |
| renomeou | `@field:Formerly("nome_antigo") val level: Int` encontra o valor antigo |
| trocou `Int` por `Double` | é convertido |

Um tipo que não pode ser salvo dá erro ao criar a chave, e não depois, com jogadores dentro.

## Tipos prontos
`STRING`, `INTEGER`, `LONG`, `DOUBLE`, `BOOLEAN`, `UUID`, `ITEM`, `TEXT` (`Component`), `LOCATION`, `enumOf(Classe, padrão)`, `listOf(tipo)`,
`mapOf(tipo)`, `object(Classe)`. Para um tipo seu:
```kotlin
val COLOR = DataTypes.of(DataTypes.INTEGER, Color::class.java, Color::asRGB, Color::fromRGB)
```
Listas, mapas e objetos lidos são cópias: depois de mudar, guarde de novo.

## O dado acompanha o bloco

| Situação | O dado |
|---|---|
| pistão empurra ou puxa, areia cai | vai junto |
| porta abre, fornalha acende, cobre envelhece ou recebe cera, tronco é descascado, terra vira grama, concreto endurece | fica |
| quebrado, explodido, queimado, trocado por outro bloco | some, e `BlockDataLostEvent` avisa |
| chunk descarrega, servidor reinicia | fica salvo |
| reset de área, modelo girado ou copiado, mundo em memória | volta ou vai junto com o modelo |
| `/clone`, `/fill`, WorldEdit, enderman carregando, `/dream chunk undo` | não é copiado |

Para um dado do **lugar**, que fica mesmo se o bloco for quebrado:
```kotlin
DreamBlock.of(block).place()[OWNER] = player.uniqueId
```

## Procurar
```kotlin
DreamBlock.`in`(chunk, MACHINE)                 // em um chunk
DreamBlock.`in`(world, MACHINE)                 // nos chunks carregados
DreamBlock.near(player.location, 10.0, MACHINE) // perto, do mais próximo ao mais longe
    .filter { it[MACHINE]?.owner == player.uniqueId }
    .forEach { it.block() }
```
Só olha chunks carregados. Não existe busca no mundo inteiro salvo em disco.

## Exemplo completo: gerador com dono e nível
```kotlin
class Generators(private val plugin: JavaPlugin) : Listener {
    data class Generator(val owner: UUID, val level: Int = 1, val nextAt: Long = 0)
    private val GENERATOR = DataTypes.key("geradores:gerador", DataTypes.`object`(Generator::class.java))

    @EventHandler
    fun place(e: BlockPlaceEvent) {
        if (e.itemInHand.type == Material.DIAMOND_BLOCK) DreamBlock.of(e.block)[GENERATOR] = Generator(e.player.uniqueId)
    }

    @EventHandler
    fun click(e: PlayerInteractEvent) {
        if (e.hand != EquipmentSlot.HAND || !e.action.isRightClick) return
        val data = DreamBlock.of(e.clickedBlock ?: return)
        val generator = data[GENERATOR] ?: return
        if (generator.owner != e.player.uniqueId) return e.player.sendMessage(Component.text("Este gerador não é seu."))
        val now = System.currentTimeMillis()
        if (now < generator.nextAt) return e.player.sendMessage(Component.text("Espere ${(generator.nextAt - now) / 1000}s."))
        e.player.inventory.addItem(ItemStack(Material.DIAMOND, generator.level))
        data[GENERATOR] = generator.copy(nextAt = now + 60_000)
    }

    @EventHandler // só o dono quebra; nos eventos de quebra o dado ainda está no bloco
    fun breakIt(e: BlockBreakEvent) {
        val generator = DreamBlock.of(e.block)[GENERATOR] ?: return
        if (generator.owner != e.player.uniqueId) e.isCancelled = true
    }

    @EventHandler // sumiu por qualquer motivo: explosão, comando...
    fun lost(e: BlockDataLostEvent) {
        val generator = e.data.get(GENERATOR) ?: return
        plugin.server.getPlayer(generator.owner)?.sendMessage(Component.text("Seu gerador nível ${generator.level} foi destruído."))
    }
}
```

## Detalhes
- `/dream check`, olhando para um bloco, mostra os dados que os plugins guardaram nele.
- Um chunk sem dados não gasta nada. Medido no servidor de teste: 1,5 µs para ler um bloco, e 55 ms para encontrar 50 mil blocos.
- É salvo dentro dos dados do chunk, do jeito que o Paper já usa. O mundo continua abrindo no Paper, que só não usa os dados.
- A limpeza `storage.prune-virgin` não apaga chunks em que um plugin guardou algo.

# Eventos

Ficam em `com.dreamserver.api.event` e são ouvidos como qualquer evento do Bukkit. **(c)** = pode ser cancelado.
```kotlin
@EventHandler
fun kill(e: PlayerKillPlayerEvent) {
    e.player.sendMessage(Component.text("Você matou ${e.victim.name} a ${e.distance.toInt()} blocos"))
    e.assists.forEach { (helper, damage) -> helper.sendMessage(Component.text("Assistência: ${damage.toInt()} de dano")) }
}

@EventHandler
fun chest(e: ContainerChangeEvent) = e.taken.forEach { logger.info("${e.player.name} tirou ${it.amount}x ${it.type} em ${e.inventory.location}") }

@EventHandler
fun blocks(e: BlocksChangedEvent) = e.changes
    .filter { it.cause == BlockChange.Cause.EXPLOSION }
    .forEach { logger.info("${it.from.material} destruído em ${it.block.location} por ${it.actor?.name}") }
```

## Jogador
| Evento | Quando |
|---|---|
| `PlayerMoveBlockEvent` (c) | anda, voa ou cavalga para outro bloco; não em teleportes |
| `PlayerChunkChangeEvent` | está em outro chunk, também por teleporte |
| `PlayerBiomeChangeEvent` | está em outro bioma |
| `PlayerFirstJoinEvent` | entrou pela primeira vez |
| `PlayerLookAtEvent` | passou a olhar para outro bloco ou entidade ao alcance |
| `PlayerStartUsingItemEvent` (c) | começou a comer, beber, mirar ou defender |
| `PlayerConnectionQualityEvent` | o ping mudou de faixa: `GOOD`, `FAIR` (acima de uns 120 ms), `POOR` (acima de uns 250 ms) |

## Combate
| Evento | Quando |
|---|---|
| `PlayerCombatEnterEvent`, `PlayerCombatLeaveEvent` | entrou em combate com um jogador ou mob, ou saiu (tempo, morte, desconexão). O tempo é `combat.seconds` no `dream.yml`, padrão 10 |
| `PlayerKillPlayerEvent` | matou outro jogador: arma, distância, dano e quem ajudou nos últimos 15 s |
| `EntityDamagedEvent` | depois do dano, com a vida final |
| `EntityHealthChangeEvent` | qualquer mudança de vida, com o motivo |
| `ShieldBlockEvent` | um escudo segurou o dano, e quanto |

## Itens
| Evento | Quando |
|---|---|
| `PlayerItemGainEvent`, `PlayerItemLoseEvent` | tem mais ou menos de um item do que no tick anterior, com a causa provável. Mudar de lugar no inventário e gastar durabilidade não contam |
| `ContainerChangeEvent` | fechou um baú depois de pôr ou tirar algo; conta só o que esse jogador fez |
| `PlayerInventoryFullEvent` | o último espaço vazio foi ocupado |
| `ArmorSetChangeEvent` | completou, trocou ou desfez um conjunto de armadura |
| `ItemDestroyedEvent` | um item no chão foi queimado, explodido ou caiu no vazio |

Causas de item: `PICKUP`, `DROP`, `CRAFT`, `TRADE`, `CONTAINER`, `USE`, `BROKEN`, `DEATH`, `CREATIVE`, e `OTHER` para plugins e comandos. Se duas coisas
acontecem no mesmo tick, vale a última.

## Blocos
| Evento | Quando |
|---|---|
| `BlocksChangedEvent` | **tudo** o que mudou em um mundo no último tick, em uma lista: de, para, causa e quem fez. Resets de área ficam de fora |
| `BlockBrokenEvent` | um jogador quebrou um bloco, com a ferramenta e os itens que caíram |
| `BlockDataChangeEvent` (em `api.data`) | um dado de bloco foi salvo ou apagado |

Causas de bloco: `PLAYER`, `EXPLOSION`, `PISTON`, `FLUID`, `FIRE`, `NATURE`, `GRAVITY`, `ENTITY`, `COMMAND`, `PLUGIN`, `OTHER` (redstone e o resto).

## Mobs e mundo
| Evento | Quando |
|---|---|
| `PetDeathEvent`, `PetTeleportEvent` (c) | um animal com dono morreu, ou vai se teleportar até ele |
| `VillagerReputationChangeEvent` | a opinião de um aldeão sobre um jogador mudou |
| `MobGoalStartEvent` | um mob começou a fazer outra coisa. Aldeões e piglins quase não usam isso. São muitos por tick |
| `ProjectileExpiredEvent` | uma flecha ou outro projétil sumiu sem acertar nada |
| `DayPhaseEvent` | nascer do sol, dia, pôr do sol ou noite, com a fase da lua |
| `WorldEmptyEvent`, `WorldOccupiedEvent` | saiu o último jogador, ou entrou o primeiro |
| `InstanceCreateEvent`, `InstanceRemoveEvent` | um mundo em memória foi criado, ou vai ser removido |
| `AreaResetEvent` (c), `AreaRestoredEvent` | ver [MODELS.md](MODELS.md) |

## Servidor
| Evento | Quando |
|---|---|
| `ServerLagStartEvent`, `ServerLagEndEvent` | em um segundo, os ticks passaram de 50 ms em média, ou voltaram ao normal. A causa é um palpite: `MEMORY`, `SPIKE` (um tick enorme) ou `LOAD` |
| `CommandExecutedEvent` | depois do comando: quem, texto, se funcionou e quanto demorou. O texto vem inteiro, inclusive senhas de plugins de login |

Um evento que ninguém ouve só custa a pergunta "alguém ouve?". `PlayerLookAtEvent`, `EntityHealthChangeEvent`, `BlocksChangedEvent` e
`MobGoalStartEvent` são os que mais trabalham quando ouvidos.
