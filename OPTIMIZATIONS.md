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
| 12 | Flush consolidation | ✅ feito, **desligado por padrão** | o Paper só junta durante leituras e durante o tick dos mundos; ver "Rede" |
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

## Algoritmos trocados (mesmo resultado do jogo, sem opção para ligar)
Medido com servidores reais, um de cada vez, na ordem antigo, novo, novo, antigo; média do tick em 35 s.

| O que mudou | Cenário | Antes | Depois |
|---|---|---|---|
| **Empurrões:** a busca para quando já achou o que o limite de colisões e o `max_entity_cramming` podem usar | 900 vacas em 6 currais, sem cramming | 72,6–74,2 ms | **17,7–24,6 ms (−71%)** |
| | 1100 vacas, 22 por curral (abaixo do limite de 24) | 24,1–30,4 ms | 23,9–26,2 ms (sem ganho) |
| **Fluidos:** busca do buraco mais próximo em largura, cada bloco visitado uma vez, em vez de todos os caminhos | 289 fontes abrindo e secando a cada 2,5 s | 88–187 ms | **40–41 ms (mais de −50%)** |
| **Ticks agendados:** um heap diz quais chunks vencem agora, em vez de olhar todos | só a coleta, 10 mil chunks esperando | 103 µs | **0,01 µs** |
| | só a coleta, 10 mil chunks vencidos que não ticam | 440 µs | **93 µs** |

| **Camas e locais de trabalho** (aldeões, portais, abelhas): a fila de seções usa um bitset só da área da busca, em vez de tabela hash | só a busca, nada por perto, raio 48 | 70–73 µs | **29 µs (−60%)** |
| | só a busca, raio 128 | 763 µs | **325 µs (−57%)** |

| **TNT:** exposição sem `fma` por software, e calculada uma vez para TNTs no mesmo ponto | 400 TNTs empilhadas a cada 3 s, processador sem FMA | 766–1323 ms | **10–11 ms (−99%)** |
| **Hoppers:** uma checagem "há entidade por perto?" no lugar de duas buscas | 8192 hoppers vazios sem nada em cima | 7,7–7,9 ms | **5,4–5,6 ms (−29%)** |

- TNT: quase todo o custo era o `Math.fma`, que o Java calcula com `BigDecimal` em processadores sem essa instrução (Intel anterior a
  2013, como o Xeon E5 v2, ou máquina virtual que a esconde). Nos outros o ganho é só o das TNTs empilhadas, não medido aqui.
  Conferido em servidor: 316 mil exposições iguais às de antes.
- Hoppers: vale para os que não têm nenhuma entidade na mesma seção de 16 blocos; com entidade por perto o caminho é o de antes.
  Conferido em servidor: 900 mil buscas puladas, nenhuma acharia algo.
- **Não feito, hopper que dorme até algo mudar:** um aviso perdido (plugin que mexe no inventário, bloco trocado sem física) trava a farm.
- **Não feito, SIMD no terreno:** o ruído é ~8% da geração, em trechos de ~6 amostras, curtos demais para vetorizar. Trocar os `ThreadLocal`
  dele também não mudou nada. O que pesa são as regras de superfície (35%) e o aquífero (9%).
- A busca por camas e trabalho era ~10% do tick com 500 aldeões sem nada por perto e caiu para ~6% (perfil). No tick inteiro a
  diferença ficou dentro do ruído da máquina (37–48 ms nos dois lados). Teste da ordem de visita: `SectionWalkTest`.
- Medidos e **não feitos** por pesarem pouco: caches do pathfinding (a busca de caminho foi 0,7% do tick com 300 mobs perseguindo
  alvos inalcançáveis) e ordenação dos sensores (2,2% com 500 aldeões).
- Ticks agendados quase não pesam em servidor pequeno (3–4 µs com 500 chunks); o ganho cresce com o número de chunks carregados.
- Se dois ticks empatam em prioridade e ordem (só entre chunks vindos do disco), o desempate já dependia da tabela hash e continua arbitrário.
- Testes: `FluidSlopeTest` (20 mil terrenos, contra a busca do jogo) e `ScheduledTicksTest` (ordem, contra um modelo que olha todos os chunks).
  Empurrões: 420 mil buscas comparadas com a busca completa em um servidor, nenhuma diferença.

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

## Rede
Opções `network.*`, todas desligadas por padrão. Medido com `benchmark/netbench.py`: 60 jogadores andando juntos entre 150 mobs,
Windows, opção ligada e desligada no mesmo servidor (duas amostras de cada).

| Opção | O que faz | CPU das threads de rede | Alocação |
|---|---|---|---|
| `send-together` | uma escrita no socket em vez de uma por pacote, fora do tick dos mundos | −45% com a barra de localização; sem ela −17%, dentro do ruído | ≈ |
| `join-packets` | os pacotes de um envio dividem um buffer | −35% | −79% |
| `compress-once` | o mesmo chat/scoreboard/tab é comprimido uma vez para todos | −18% (só chat, 20 mensagens/s) | ≈ |
| **as três juntas** | | **−64%** (com a barra), **−50%** (sem a barra, com chat) | **−71% a −79%** |

- Proteções: `slow.wait-over-kb` (chunks esperam quem não acompanha), `slow.drop-over-mb` (desconecta quem acumula demais),
  `per-address.open` e `per-address.per-minute` (conexões por IP, contando pings; não valem para a própria máquina nem atrás de proxy).
- Não feito: guardar o pacote já codificado. Codificar é ~13% da CPU de rede, quase tudo em pacotes pequenos, e plugins que mudam
  pacotes no lugar veriam o resultado de outro jogador.
- Não feito: menos cópias na leitura. O que chega dos jogadores é cerca de 1% dos pacotes.
- **Barra de localização**: `locator-bar.every-ticks: 1` atualiza uma vez por tick, com a posição final, em vez de a cada movimento
  (o jogo volta e refaz cada movimento ao validar, e enviava a ida e a volta). 80 jogadores juntos: thread principal **−60%**,
  rede **−57%**, KB/s −36%; com `send-together` e `join-packets` já ligados, thread principal −59%, rede −33%. Valores maiores economizam mais,
  com a barra menos suave. Quem não usa a barra pode desligar com `gamerule locator_bar false`.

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

## Compressão de mundos (arquivos de região)
Comando `/dream region bench [chunks]` mede cada codec em chunks reais do servidor
(resultado salvo em `region-benchmark.txt`; referência em `benchmark/results/20261216-region-codecs.txt`).

Medido em 1500 chunks reais (média ~51 KB sem compressão), por chunk, Windows (zlib Java):

| Codec | Tamanho | Comprimir | Descomprimir |
|---|---|---|---|
| deflate vanilla (zlib novo por chunk) | 8,75 MiB | 1530 µs | 183 µs |
| deflate DreamServer (zlib reutilizado) | 8,75 MiB (mesmo formato) | 1502 µs | **148 µs (−19%)** |
| zstd 3 + dicionário 32 KiB (**padrão do zstd**) | 8,90 MiB (+1,7%) | **243 µs (6,2× mais rápido)** | **67 µs (2,7×)** |
| zstd 6 + dicionário | **7,85 MiB (−10%)** | 756 µs (2×) | 65 µs |
| lz4 (vanilla) | 14,59 MiB (+67%) | 214 µs | 112 µs |

- No salvamento, a compressão deflate era ~94% do custo (NBT: 150 µs para escrever, 257 µs para ler).
- Dicionários maiores que 32 KiB não comprimiram melhor e foram mais lentos; 32 KiB é o padrão.
- libdeflate nativa (Velocity) é usada para comprimir em Linux/macOS automaticamente; não medida aqui (sem Linux).
- Integridade: deflate → zstd → (jogo carrega e salva) → deflate: 8130 chunks idênticos byte a byte, 0 diferentes.
