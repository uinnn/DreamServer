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
