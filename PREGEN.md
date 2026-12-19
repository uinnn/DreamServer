# Pré-geração e ferramentas de chunk

## `/dream pregen`
Gera o terreno antes de os jogadores chegarem, com o servidor ligado.

| Comando | O que faz |
|---|---|
| `/dream pregen start 5000` | 5000 blocos para cada lado de onde você está |
| `/dream pregen start 5000 circle spawn` | círculo em volta do spawn |
| `/dream pregen start 5000 square 1000 -2000 world_nether` | centro e mundo escolhidos |
| `/dream pregen start border` | tudo dentro da borda do mundo |
| `/dream pregen status` | progresso, velocidade, tempo restante e o que está limitando |
| `/dream pregen pause \| resume \| cancel [mundo]` | o que já foi gerado fica |

- **Continua sozinha** depois de reiniciar (`pregen.auto-resume`). O progresso fica em `dreamserver-pregen.json`, na pasta da dimensão.
- **Funciona com o servidor vazio**, mesmo quando ele pausa por falta de jogadores.
- **Velocidade:** sem ninguém online usa tudo o que pode. Com jogadores, recua quando o tick médio passa de `pregen.max-mspt`
  ou quando um tick atrasa mais de 25 ms. Para também quando o disco não acompanha.
- **Não repete trabalho:** chunks prontos só são conferidos (5025 em 4 s).
- **`storage.prune-virgin` respeita** as áreas pré-geradas. Sem isso, elas seriam apagadas no próximo início.
- **Medido** (20 threads, computador com outros trabalhos rodando): 100 a 125 chunks novos por segundo. Com 900 mobs e um
  jogador, a média do tick não mudou (14,4 ms); o pior tick em um minuto foi de 72 ms.

| `dream.yml` | Padrão | |
|---|---|---|
| `pregen.max-mspt` | `40` | com jogadores, vai mais devagar acima disso |
| `pregen.max-in-flight` | `0` | chunks ao mesmo tempo (0 = pelo número de processadores) |
| `pregen.auto-resume` | `true` | continuar depois de reiniciar |
| `pregen.pause-with-players` | `false` | só trabalhar com o servidor vazio |

## `/dream chunk`
Vale para o chunk em que você está. No console, ou para outro lugar, acrescente `x z mundo` (coordenadas de chunk: bloco ÷ 16).

| Comando | O que faz |
|---|---|
| `info` | bioma, estruturas, entidades, blocos com função, se é chunk de slime |
| `top` | os chunks carregados mais cheios, com teleporte |
| `regen [raio] [entities]` | volta ao terreno original; mostra o que muda e pede confirmação |
| `undo` | desfaz a última regeneração, com o que havia nos baús (até reiniciar) |
| `relight [raio]` | recalcula a luz |
| `resend [raio]` | reenvia aos jogadores (blocos fantasmas) |
| `keep` / `release` / `kept` | manter carregado, soltar, listar (a mesma lista do `/forceload`) |
| `clear <items\|xp\|monsters\|animals\|all> [raio]` | remove entidades; nomeadas e domesticadas ficam |

**Como a regeneração funciona** (`ChunkRegenerator`): o terreno original é gerado à parte, na memória, com os vizinhos de que
depende (árvores e estruturas atravessam bordas). Depois só os blocos diferentes são trocados, até 8 ms por tick, sem drops e
sem tocar nos chunks em volta. Um chunk trocado por inteiro (33 mil blocos) levou 0,3 s.

- Entidades ficam como estão, a não ser com `entities`. `undo` não traz entidades de volta.
- A decoração (estalactites, fungos, trepadeiras) pode sair um pouco diferente da primeira vez: no jogo, ela depende da ordem em
  que os chunks vizinhos foram gerados. O relevo é igual.
- Usa a seed e a versão atual: em mundos de versões antigas, o terreno pode não combinar com os vizinhos.
