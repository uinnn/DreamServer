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
