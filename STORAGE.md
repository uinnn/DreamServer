# DreamServer — Compressão de mundos

## Formatos
| `server.properties` → `region-file-compression` | Quem lê | Observação |
|---|---|---|
| `deflate` (padrão) | qualquer servidor/ferramenta | DreamServer grava o mesmo formato, mais rápido (zlib reutilizado; libdeflate em Linux/macOS) |
| `zstd` | **só DreamServer** | ~6× mais rápido para salvar, ~2,7× para carregar, mesmo tamanho (nível 3 + dicionário) |
| `lz4`, `gzip`, `none` | vanilla 1.20.5+ / todos / todos | opções do vanilla |

Chunks de formatos diferentes convivem no mesmo arquivo: cada chunk guarda o próprio formato. Trocar o formato
vale para os chunks salvos dali em diante; para converter tudo de uma vez use `storage.convert-on-startup`.

## Usando zstd
1. `server.properties`: `region-file-compression=zstd`
2. Reinicie. Com `storage.zstd-auto-train: true` (padrão), um dicionário é treinado em segundo plano a partir
   dos chunks existentes (precisa de ≥ 200 chunks salvos) e passa a ser usado nas próximas gravações.
3. Opcional, para converter o mundo inteiro já no boot: `dream.yml` →
   ```yaml
   overrides:
     storage:
       convert-on-startup: zstd
   ```
   Depois de um boot, volte para `none`.

## Voltando para deflate (abrir o mundo no Paper/vanilla/ferramentas)
`server.properties` → `region-file-compression=deflate` e `dream.yml` → `storage.convert-on-startup: deflate`,
reinicie uma vez. Todos os chunks voltam ao formato padrão (verificado: conteúdo idêntico byte a byte).

## Dicionários
- Ficam em `zstd-dictionaries/<id>.dict` e também em `<mundo>/dreamserver/zstd-dictionaries/`.
- Cada chunk grava o id do dicionário que usou: treine novos quando quiser (`/dream region train`), os chunks antigos
  continuam legíveis **enquanto o arquivo .dict existir**. **Não apague dicionários** e copie a pasta junto ao mover mundos.
- Tamanho 32 KiB: medido como o melhor (maiores não comprimem melhor e são mais lentos).

## Configuração (`dream.yml` → `overrides.storage.*`)
| Chave | Padrão | |
|---|---|---|
| `fast-deflate` | `true` | implementação rápida do deflate (mesmo formato) |
| `deflate-level` | `6` | 1 (rápido) a 9 (menor) |
| `zstd-level` | `3` | 1–22; 6 = ~10% menor e ainda 2× mais rápido que deflate |
| `zstd-dictionary` | `auto` | `auto` (mais novo), `none` ou um id |
| `zstd-auto-train` | `true` | treinar no boot se não houver dicionário |
| `zstd-train-samples` | `20000` | máximo de chunks lidos para treinar |
| `convert-on-startup` | `none` | `deflate` ou `zstd`: reescreve todas as regiões antes de carregar os mundos |

## Comandos
- `/dream region info` — formato ativo, nível, dicionário, se a libdeflate nativa está disponível
- `/dream region bench [chunks]` — compara todos os codecs em chunks reais deste servidor
- `/dream region iobench [chunks]` — tempo de salvar/carregar `.mca` × `.dreg` com chunks reais
- `/dream region train [chunks]` — treina um dicionário novo (em segundo plano) e passa a usá-lo

## Analisador de disco
Mostra para onde vai o espaço e quanto cada técnica economizaria **nos seus dados**. Só leitura.

**No jogo** (`/dream disk`, permissão `dreamserver.command.dream`):
| Comando | O que mostra |
|---|---|
| `/dream disk` | tamanho da pasta do servidor, maiores pastas, mundos |
| `/dream disk world [mundo]` | pastas do mundo; arquivos de região: dados úteis × padding de setor × setores livres, compressão, `.mcc` |
| `/dream disk chunks [mundo] [n]` | peso de cada campo do chunk, chunks virgens, seções só de ar e economia estimada de cada técnica |
| `/dream disk report` | tudo, de todos os mundos, em `disk-report.txt` |

**Fora do servidor** (qualquer servidor Java, inclusive vanilla/Paper):
```
python tools/disk_analyzer.py /caminho/do/servidor [--samples 5000] [--json resultado.json]
```
Lê chunks deflate/gzip/none; chunks zstd do DreamServer com `pip install zstandard` (usa os dicionários do servidor).

## Contêiner sem setores (`.dreg`)
O Anvil grava cada chunk em múltiplos de 4 KiB; chunks comprimidos têm em média ~1,4 KiB, então ~40% dos `.mca`
(e ~80–90% de `entities`/`poi`) é espaço vazio. O formato `.dreg` do DreamServer grava os chunks um atrás do outro.

```yaml
# dream.yml
overrides:
  storage:
    container: dream   # anvil = .mca (vanilla), dream = .dreg
```
Reinicie: todos os `.mca` viram `.dreg` no boot (cada chunk é conferido byte a byte antes de o `.mca` ser apagado).
Voltar: `container: anvil` e reiniciar — os `.dreg` viram `.mca` de novo e o mundo abre no Paper/vanilla/ferramentas.

- **Medido:** 62 MiB → 37 MiB (−40%) no mundo de teste, ida e volta sem perda (7387 chunks não tocados idênticos byte a byte).
- **Salvar/carregar** (`/dream region iobench`, 3000 chunks reais): salvar −41% (zstd) / −22% (deflate),
  regravar −29% / −12%, carregar +3–5% (verificação CRC32C de cada chunk), tamanho −25%.
- **Funciona com qualquer compressão** (deflate, zstd + dicionário, lz4): o conteúdo de cada chunk é o mesmo do Anvil.
- **Append-only:** chunks salvos de novo deixam a versão antiga como lixo; quando o lixo passa de 30% o arquivo é
  compactado automaticamente (troca atômica).
- **Proteção contra crash:** cada registro tem CRC32C e número de sequência; índice inconsistente → reconstruído a partir
  dos registros; escrita interrompida no fim do arquivo → descartada ao abrir. Ambos testados.
- Ferramentas externas (MCA Selector, Amulet, Chunky) não leem `.dreg`: volte para `anvil` antes de usá-las.

## Camada fria (opcional)
No boot, antes de carregar os mundos, regiões `.dreg` que não foram escritas há `idle-hours` têm todos os chunks
recomprimidos em zstd de nível alto (com o dicionário ativo). O zstd descomprime na mesma velocidade em qualquer nível,
então carregar continua igual e os arquivos ficam menores. Cada chunk só é trocado depois de ser descomprimido de volta e
comparado com o original. Qualquer escrita nova tira a região da camada fria.

```yaml
overrides:
  storage:
    container: dream          # obrigatório
    cold-tier:
      enabled: true           # padrão false
      idle-hours: 72          # sem escrita há 3 dias = fria
      zstd-level: 19
      max-seconds: 60         # limite por boot; o resto fica para o próximo
```
Medido no mundo de teste: 65 regiões / 16.984 chunks, 81,6 MB → 57,4 MB (−30%, inclui compactação e chunks deflate
convertidos); ~10 ms por chunk no boot; 930 chunks frios carregados no jogo sem erro.

## Não salvar luz e heightmaps (opcional)
```yaml
overrides:
  storage:
    save:
      drop-light: true        # padrão false
      drop-heightmaps: true   # padrão false
```
Só o armazenamento de chunks é afetado (não `entities`/`poi`), e o chunk na memória não muda: o filtro age numa cópia
na hora de gravar. Sem luz, as marcas de "iluminado" (`isLightOn`, `starlight.light_version`) também saem, então o
Moonrise reilumina o chunk ao carregar; heightmaps ausentes são recalculados pelo vanilla.

- **Medido:** chunks completos 9,33 → 7,65 KiB comprimidos (−18%). No Anvil o padding de setor esconde boa parte
  (arquivo −3%); no `.dreg` o ganho é integral.
- **Correção:** depois de recarregar, a luz recalculada foi idêntica à original em todos os chunks cujos blocos eram
  iguais (0 valores de luz diferentes).
- **Custo:** cada chunk é reiluminado ao carregar: ~900 µs de CPU por chunk no Palecrest, mais que todo o resto do carregamento.

## Podar chunks virgens (opcional, mais agressivo)
No boot, antes de carregar os mundos, chunks gerados onde nenhum jogador ficou por perto são apagados de `region`,
`entities` e `poi` juntos; o servidor os gera de novo pela seed quando alguém se aproxima.

```yaml
overrides:
  storage:
    prune-virgin:
      enabled: true              # padrão false
      max-inhabited-ticks: 0     # 0 = nenhum jogador ficou perto; 1200 = até 1 minuto
      keep-spawn-radius: 16      # chunks ao redor do spawn nunca são podados
      max-seconds: 120           # limite por boot
```
Proteções: só poda um chunk se **os 8 vizinhos** também forem virgens (ou não existirem), então nenhum chunk mantido
encosta num regenerado (sem emendas de árvores/estruturas); entidades saem junto (sem animais duplicados).

- **Medido no mundo de teste (`run/`, já explorado):** 1979 de 15.671 chunks podados no overworld.
- **Custo:** regenerar é geração de mundo de novo (muito mais CPU que ler do disco). Carregar centenas de chunks
  podados de uma vez trava o tick por segundos (o watchdog avisa), igual a gerar terreno novo.
- **Atenção:** a regeneração usa a seed e a versão atual do jogo. Depois de atualizar a versão do Minecraft, áreas
  podadas podem voltar diferentes (novo terreno/biomas). Desligue a poda antes de atualizar ou aceite isso.
- Alterações feitas sem jogador por perto (WorldEdit, plugins, explosões em áreas vazias) se perdem nos chunks podados.

## Entidades enxutas (opcional)
```yaml
overrides:
  storage:
    save:
      lean-entities: true   # padrão false
```
Não grava campos de entidade cujo valor é exatamente o que o jogo assume quando o campo falta (conferido no código de
leitura desta versão): `Motion` zerado, `fall_distance`/`Fire`/`PortalCooldown`/`TicksFrozen`/`HurtTime`/`DeathTime`/
`AbsorptionAmount` = 0, flags falsas (`OnGround`, `Invulnerable`, `Silent`, `NoGravity`, `NoAI`, `PersistenceRequired`...),
e atributos com o valor padrão do tipo e sem modificadores. Campos do Paper (`Paper.Origin`, `SpawnReason`) são mantidos.

- **Correção:** `/dream debug lean-entities` salva cada entidade carregada, aplica o filtro, recria a entidade a partir dele e
  compara: 94 entidades, 0 com estado diferente.
- **Ganho:** NBT −27%, mas comprimido só **−4%** (os campos removidos já comprimiam quase a zero). Entidades são ~3% do mundo.

## Formato Lucid (opcional)
Seções dos chunks (blocos e biomas) gravadas no formato binário que o servidor já usa para mandar chunks aos
jogadores, em vez de NBT decodificado pelos Codecs. O resto do chunk continua NBT.

```yaml
overrides:
  storage:
    container: dream      # obrigatório
    chunk-format: lucid   # padrão nbt
```
- **Medido no Palecrest (1200 chunks completos, com o arquivo e a luz, contra Anvil + deflate do Paper):** salvar
  2520 → 448 µs (**5,6×**), carregar 1101 → 318 µs (**3,5×**). No servidor inteiro, carregar os 31 mil chunks do mundo usa
  cerca de 2,2× menos CPU: o resto do carregamento não é armazenamento. Antes esta página dizia 9×, que era só a conversão dos blocos.
- **Disco, mundo inteiro (31.189 chunks), com a luz guardada:** 197,1 MB em `.mca` → 97,3 MB (**−51%**); com a camada
  fria, 79,4 MB (**−60%**). Vale treinar um dicionário depois de mudar para Lucid (`/dream region train`): −4%.
- **Deixe `drop-light` desligado com Lucid.** Economiza 6% de disco, mas refazer a luz custa ~900 µs por chunk, três vezes
  tudo o que o Lucid gasta para carregar.
- **Quem lê um chunk que ainda espera para ser gravado** recebe uma cópia dos blocos. Até a versão 6243d25 ele os levava embora,
  e o chunk era gravado sem blocos.
- **Conversão automática:** com `lucid`, cada chunk vira Lucid quando é salvo; com `nbt`, os chunks Lucid voltam a NBT
  quando o mundo carrega (o mundo volta a abrir no Paper puro depois de `container: anvil`).
- **Conversão manual:** `/dream region convert lucid` agenda a conversão do mundo inteiro para o próximo boot (antes de
  qualquer chunk carregar; chunks de versões antigas passam pelo DataFixer primeiro). Chunks ainda não gerados por
  completo ficam em NBT até serem salvos. Testado: 6214 chunks convertidos e de volta, 0 erros.
- **Proteções:** qualquer gravação que não seja Lucid recebe o NBT completo; Anti-Xray ligado desativa o Lucid.
- **Antes de atualizar o Minecraft:** volte para `chunk-format: nbt` e inicie uma vez na versão antiga. Os IDs de blocos
  mudam entre versões; se um chunk Lucid de outra versão for encontrado, o servidor para no boot sem alterar nada.
- **Testado:** 1009 chunks gravados em Lucid, recarregados e convertidos de volta, blocos alterados preservados, 0 erros.
