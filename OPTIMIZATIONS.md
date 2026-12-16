# DreamServer — status das otimizações

Medições com `benchmark/` (seed fixa, 2000 mobs, sem jogadores). "Paralelo" = `ab.py` (dois servidores ao mesmo tempo, MSPT ruidoso); "sequencial" = runs um depois do outro.

| # | Ideia | Status | Resultado medido |
|---|-------|--------|------------------|
| — | Cache de templates de estrutura | ✅ feito | heap vivo 321 → 302 MB (−6%) |
| 20 | Benchmark reproduzível | ✅ feito | `benchmark/` (benchmark, ab, compare, alloc_sites) |
| 19 | Flags/GC recomendados | ✅ feito | `start-scripts/`, aviso no boot |
| 13 | Boxing / alocação em hot paths | ✅ feito | `PathType.values()` era 3,5% da alocação |
| 16 | Objetos temporários | ✅ parcial | scratch set reutilizado, `addAll` vazio, iteradores de fluido (~4,4% da alocação). `AABB`/`Vec3` são imutáveis e não podem ir para pool com segurança |
| 14 | Deduplicar strings | ✅ feito | `-XX:+UseStringDeduplication` nos scripts: −6 MB de `byte[]` |
| 12 | Flush consolidation | ⏭️ já no Paper | `FlushConsolidationHandler` |
| 11 | Compressão nativa | ⏭️ já no Paper | libdeflate + cipher do Velocity |
| 5 | Inactive tick agressivo | ⏭️ já no Paper | entity activation range + throttle de goal selector inativo |
| 2 | Throttle de sensores/goals | ✅ via DAB | |
| 1 | DAB (dynamic activation of brain) | ✅ feito, **desligado por padrão** (`dream.yml` → `dab.enabled`) | sequencial: MSPT −19%, alocação −22% (sem jogadores = efeito máximo) |
| 15 | Compartilhar paletas | ⏭️ não feito | Paper usa paleta hash única de propósito (CPU > RAM); ganho estimado 2–5% |
| 18 | Compactar luz | ⏭️ já no Moonrise | um array por seção em repouso, pool de arrays |
| 7 | Redstone mais rápida | ⏭️ já no Paper, **recomendado** | `paper-world-defaults.yml` → `misc.redstone-implementation: ALTERNATE_CURRENT`: MSPT −16% com 400 clocks. Não é padrão: muda a ordem de updates em casos raros |
| 6 | Hoppers | ⏭️ já no Paper | patch "Optimize Hoppers"; o custo restante é semântica vanilla (busca de item por AABB, `getMaxStackSize` via componentes) |
| 4 | Entity tracker multithread | ❌ não feito | 2,8% da CPU no benchmark; risco de concorrência com plugins alto demais para o ganho |
| 3 | Pathfinding assíncrono | ❌ não feito | 2,5% da CPU; o DAB já reduz; async quebraria plugins que leem paths no tick |
| 8 | Lookup de blocos | ⏭️ já no Moonrise | `getBlockState` 1,3% da CPU |
| 9 | Cache de receitas | ⏭️ sem evidência | 0,1% da CPU; precisa de cenário com crafters automáticos |
| 10 | Stats/advancements | ⏭️ sem evidência | 0,3% da CPU; só pesa com jogadores (o benchmark ainda não tem bots) |
| — | Watchdog busy-spin (bug) | ✅ corrigido | `WatchdogThread` ia de 3,6% das amostras de CPU para 0 |

## Configuração (`dream.yml`)
Criado no primeiro boot. Qualquer opção pode ser sobrescrita com `-Ddreamserver.<caminho>=valor`
(ex.: `-Ddreamserver.dab.enabled=true`).

## Cenários do benchmark
`--hoppers N` (cadeias de 16 hoppers carregadas + hoppers ociosos), `--redstone N` (clocks de observer + fio + lâmpadas),
`--world-defaults arquivo.yml` (copiado para `config/paper-world-defaults.yml`).

## Block entities decorativos
Um block entity marcado como decorativo continua no mundo com os mesmos dados (o cliente vê igual:
placas, banners, cabeças, baús), mas **não tica, não é container, não abre menu e o comparador lê 0**.

- Marcar uma região: `/dream decorate x1 y1 z1 x2 y2 z2 [mundo] [force]` (desfazer: `undecorate`).
  Containers com itens são pulados; `force` marca mesmo assim e os itens ficam guardados até o `undecorate`.
- Item que já coloca decorativo: `/dream give hopper [qtd]`.
- Conferir o bloco que você está olhando: `/dream check`.
- Plugins: `TileState#getPersistentDataContainer()` com a chave `dreamserver:decorative` (byte 1).
- Permissão: `dreamserver.command.dream` (op).
- Limitação: quebrar um bloco decorativo dropa o item normal (a marca não volta no item).

Benchmark (400 cadeias de hoppers, sequencial): MSPT **5,88 → 1,47 ms (−75%)**, pico 25 → 3 ms.

## Templates de servidor
Detalhes em [TEMPLATES.md](TEMPLATES.md). ~90 chaves próprias + pontes para qualquer gamerule e qualquer opção do Paper.

Benchmark (2000 mobs + 100 cadeias de hoppers, sequencial, ordem alternada):

| Template | MSPT médio |
|---|---|
| vanilla | 24,2 ms |
| survival (DAB) | 17,8–20,3 ms |
| prison | 19,0–22,0 ms (≈ survival: a carga do benchmark é de mobs invocados, que prison não remove) |
| lobby (sem IA, sem tick de block entities) | **12,8 ms (−47%)** |

O ganho de prison/creative/minigame aparece em mundos com plantações, fluidos, spawn natural e jogadores,
que este benchmark ainda não simula. Testes funcionais confirmados: água/areia/trigo congelados em prison,
drops e dano de explosão desligáveis, limite de itens por chunk (19 → 10), todos os 9 templates sem avisos.
