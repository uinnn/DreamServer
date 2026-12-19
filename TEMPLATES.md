# DreamServer — Templates

Templates definem **quais funcionalidades do servidor rodam**. Um servidor de prison não precisa de plantações
crescendo, água escorrendo ou advancements; um lobby não precisa de quase nada. Cada template desliga o que o
tipo de servidor não usa, e tudo o que não for desligado continua idêntico ao Paper.

## Escolhendo o template
`dream.yml`:
```yaml
template: prison          # arquivo templates/prison.yml
overrides:                # vence o template
  block-ticks:
    crop-growth: true
worlds:                   # exceções por mundo (vencem tudo)
  world_nether:
    entities:
      spawning:
        monsters: true
```
Também vale `-Ddreamserver.<chave>=<valor>` na linha de comando (ex.: `-Ddreamserver.ai.dab.enabled=true`).

**Prioridade:** padrão (vanilla) < templates pais < template ativo < `overrides` < seção `worlds` do template < `worlds` do `dream.yml`.

**Todas as opções estão no próprio arquivo.** O servidor escreve no `dream.yml` e nos templates cada opção que existe, com a explicação
do que muda ao ligar, desligar, aumentar ou diminuir. As que você não escolheu ficam com `#` na frente, mostrando o valor em uso: para
mudar, apague o `#` e troque o valor. Seus valores e os comentários no fim das linhas deles ficam; o arquivo de antes deste formato vira
`dream.yml.old`.

**Erro de digitação:** o servidor não liga (ou não recarrega) e diz a linha, em vez de ignorar o arquivo. Nada é sobrescrito.

## Criando templates
Qualquer `.yml` em `templates/` é um template; o nome do arquivo é o id.
```yaml
name: Meu Skyblock PvP
description: Skyblock com PvP e sem phantoms
extends: skyblock          # herda tudo; pode ser uma lista: [skyblock, outro]
settings:
  world:
    pvp: true
    spawners:
      phantoms: false
worlds:
  arena:
    entities:
      ai:
        monsters: false
```
Os valores dos templates embutidos são escritos uma vez e nunca trocados: edite à vontade.

## Comandos (`dreamserver.command.dream`, op)
| Comando | O que faz |
|---|---|
| `/dream template list` | lista templates (com herança) |
| `/dream template info [nome]` | configurações do template; no ativo mostra o resultado final |
| `/dream template use <nome>` | troca o template ativo e recarrega |
| `/dream template reload` | relê `dream.yml` e `templates/` sem reiniciar |
| `/dream template settings [filtro]` | todas as chaves, valor efetivo, padrão e descrição |
| `/dream template world [mundo]` | o que está diferente do vanilla naquele mundo |
| `/dream template set <chave> <valor> [mundo]` | grava em `dream.yml` (overrides ou worlds) e recarrega |
| `/dream template unset <chave> [mundo]` | remove do `dream.yml` e recarrega |
| `/dream template create <nome> [base]` | cria `templates/<nome>.yml` herdando de `base` (padrão: o ativo) |
| `/dream template diff <a> <b>` | o que muda entre dois templates (com herança) |

No boot o console mostra o template, a cadeia de herança, **tudo o que está diferente do vanilla** e avisos
para chaves, blocos, entidades ou estruturas desconhecidos.

## Chaves
Use `/dream template settings` para a lista viva com descrições. Resumo:

**block-ticks** (random ticks): `random-ticks` (mestre), `crop-growth`, `sapling-growth`, `plant-growth`, `grass-spread`,
`leaf-decay`, `ice-and-snow-melt`, `copper-oxidation`, `farmland-moisture`, `amethyst-growth`, `dripstone`, `eggs`,
`fluid-random-ticks`, `disabled-blocks: [ids]`

**block-physics**: `water-flow`, `lava-flow`, `fire-spread`, `gravity`, `precipitation-effects`, `lightning`,
`explosion-block-damage`, `farmland-trampling`, `coral-death`

**block-entities**: `ticking` (mestre), `hoppers`, `furnaces`, `brewing-stands`, `beacons`, `spawners`, `campfires`,
`disabled-ticking: [tipos]`, `decorative-types: [tipos]` (sempre decorativos: sem tick, sem container)

**entities**: `ai.monsters|animals|ambient|water|villagers|golems`, `ai.disabled-types: [tipos]`,
`spawning.monsters|animals|ambient|water`, `spawning.disabled-types: [tipos]`, `breeding`, `chicken-eggs`,
`sheep-eat-grass`, `enderman-block-pickup`, `push`, `mob-fall-damage`, `portal-travel`,
`limits.items-per-chunk`, `limits.xp-orbs-per-chunk`, `limits.mobs-per-chunk` (anti-lag; -1 = sem limite; spawns por comando/plugin nunca são bloqueados)

**world**: `block-drops`, `weather-cycle`, `nether-portals`, `end-portals`, `raids`, `spawners.phantoms|patrols|wandering-traders|cats|village-sieges`,
`view-distance`, `simulation-distance`, `difficulty`, `pvp`, `fixed-time`, `spawn-limits.*`, `ticks-per-spawn.*`,
`disabled-structures: [ids]` (só em chunks novos)

**players** (servidor inteiro): `advancements`, `statistics`, `recipe-unlocks`, `hunger`, `fall-damage`, `damage`, `item-pickup`, `item-durability`, `xp-orbs`

**storage** (servidor inteiro): `fast-deflate`, `deflate-level`, `zstd-level`, `zstd-dictionary` (auto/none/id),
`zstd-auto-train`, `zstd-train-samples`, `convert-on-startup` (none/deflate/zstd). Ver STORAGE.md.

**ai.dab**: `enabled`, `start-distance`, `max-tick-interval`, `activation-dist-mod`

**Pontes para o que já existe:**
- `gamerules.<nome>: valor` — qualquer gamerule, por mundo.
- `paper-world.<caminho>` — qualquer opção de `paper-world-defaults.yml` (ex.: `paper-world.misc.redstone-implementation: alternate-current`).
- `paper-global.<caminho>` — qualquer opção de `paper-global.yml`.
  (O tempo até um item no chão sumir não é do Paper: fica em `item-despawn-rate`, no `spigot.yml`.) Exemplos úteis:
  `paper-world.tick-rates.hopper-transfer: 8`, `paper-world.collisions.max-entity-collisions: 2`,
  `paper-world.entities.armor-stands.tick: false`.
  Os valores são aplicados na memória (os arquivos do Paper não são alterados) e voltam ao original quando o template deixa de defini-los.
  Depois de `/paper reload`, rode `/dream template reload`.

## Templates embutidos
| Template | Herda | Para quê |
|---|---|---|
| `vanilla` | — | referência; não muda nada |
| `survival` | vanilla | DAB ligado |
| `performance` | survival | Alternate Current, menos colisões, merge maior, tick-rates mais leves, limites por chunk (400 itens, 100 orbs, 120 mobs) |
| `skyblock` | survival | sem clima/raios/derretimento; fluidos ligados (geradores) |
| `prison` | vanilla | sem random ticks, fluidos, gravidade, spawn natural, advancements, portais |
| `rankup` | prison | + sem fome e sem durabilidade |
| `creative` | vanilla | nada cresce, queima, cai ou spawna |
| `minigame` | creative | arenas congeladas, sem block entities de produção |
| `lobby` | minigame | o mínimo absoluto: sem IA, sem tick de block entities, tempo fixo, pacífico |

## Validação (testes automatizados pelo console)
| Interruptor | vanilla | desligado |
|---|---|---|
| `block-physics.water-flow` / `gravity` / `block-ticks.random-ticks` (prison) | água espalha, areia cai, trigo cresce | nada acontece |
| `world.block-drops` | bloco quebrado dropa item | não dropa |
| `block-physics.explosion-block-damage` | TNT quebra pedra | não quebra |
| `entities.limits.items-per-chunk: 10` | 19 itens no chunk | 10 |
| `entities.ai.animals` | 18 de 35 vacas andaram em 15 s | 0 |
| `world.nether-portals` | portal forma | não forma |
| `block-entities.hoppers` | itens chegam ao baú | não chegam |
| reload ao vivo (`/dream template set/unset`) | — | hoppers param e voltam sem reiniciar |
| `world.disabled-structures` | `/locate` acha a vila | `/locate` responde na hora que não existe; ids inválidos são avisados |
| todos os 9 templates embutidos | — | carregam sem nenhum aviso |

Não validado funcionalmente ainda: `block-physics.fire-spread` (o fogo só espalha perto de jogadores).
