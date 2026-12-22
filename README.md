<div align="center">

# DreamServer

**Um servidor de Minecraft baseado no [Paper](https://github.com/PaperMC/Paper): mais leve com muita gente junta, mundos menores no disco e ferramentas prontas para quem cuida do servidor.**

![Minecraft 26.3](https://img.shields.io/badge/Minecraft-26.3-62B47A)
![Java 25](https://img.shields.io/badge/Java-25-E76F00)
![Baseado no Paper](https://img.shields.io/badge/baseado_no-Paper-344CEB)
[![Licença](https://img.shields.io/badge/licen%C3%A7a-GPLv3-blue)](LICENSE.md)

[Ganhos](#ganhos-medidos) · [Recursos](#recursos) · [Começar](#começar) · [Configurar](#configurar) · [Para plugins](#para-plugins) · [Documentação](#documentação)

</div>

---

## Em resumo

| | Ganho | Onde |
|---|---|---|
| 🧵 Thread principal com 80 jogadores juntos | **−60% de CPU** | barra de localização uma vez por tick |
| 🌐 Threads de rede com 60 jogadores juntos | **−50% a −64% de CPU** | envio agrupado, buffer único e compressão compartilhada |
| ⚙️ Tick com 400 cadeias de funis | **−75%** (5,88 → 1,47 ms) | blocos decorativos |
| 🐄 Tick com 2000 mobs longe de jogadores | **−19%** (16,5 → 13,3 ms) | mobs distantes pensam menos (DAB) |
| 💾 Salvar e carregar um chunk | **5,6× e 3,5× mais rápido** | formato Lucid |
| 📦 Tamanho do mundo no disco | **−40%** (62 → 37 MiB) | arquivos sem espaço vazio (`.dreg`) |

**Funciona no Paper, funciona aqui.** Com a configuração de fábrica, o jogo se comporta como no Paper. As opções que mudam alguma coisa
vêm desligadas, e você liga só o que quiser em um único arquivo, o `dream.yml`.

> Os números são dos cenários descritos em cada tabela, quase todos pesados de propósito. Eles **não se somam**, e no seu servidor o ganho
> depende do que pesa nele. O [profiler](#profiler) embutido mostra o que pesa.

## Ganhos medidos

> Medidos na versão 26.4 do DreamServer. Ainda não foram repetidos na 26.3.

### Rede

60 jogadores falsos andando no mesmo lugar entre 150 mobs, no Windows. Cada opção foi ligada e desligada no mesmo servidor.

| Opção (`network.`) | O que muda | CPU das threads de rede | Outros ganhos |
|---|---|---|---|
| `send-together` | uma escrita no socket em vez de uma por pacote | **−45%** com a barra de localização ¹ | −75% de leituras no socket do cliente |
| `join-packets` | pacotes do mesmo envio dividem um buffer | **−35%** | **−79%** de alocação |
| `compress-once` | chat, placar e tab iguais são comprimidos uma vez para todos | **−18%** (só chat) | |
| **as três juntas** | | **−64%** com a barra, **−50%** sem ela | −71% a −79% de alocação |
| `locator-bar.every-ticks: 1` ² | a barra é atualizada uma vez por tick, e não a cada movimento | **−57%** | **−60%** na thread principal, −36% de KB/s |

¹ Sem a barra de localização foi −17%, dentro do ruído da medição. ² Medido com 80 jogadores e 100 mobs.

| Outras opções de rede | Resultado |
|---|---|
| Compressão no nível 4 em vez do 6 | −54% de tempo por chunk, com 4% a mais de bytes |
| `entities.far-distance` | 366 → 164 pacotes pequenos por segundo com 100 mobs distantes |
| `chunks.look-first` | entre os 80 primeiros chunks, os da frente do jogador passam de 47% para 76% |
| `chunks.share` | chunks iguais são montados e comprimidos uma vez para todos; conferidos byte a byte |
| `max-kb-per-second` | só os chunks esperam; o chat levou 15 ms com e sem o limite |
| Montar o pacote de um chunk (sempre ativo) | 0,04 → 0,03 ms |

### Tick e CPU

| Melhoria | Cenário | Resultado | De fábrica |
|---|---|---|---|
| Blocos decorativos | 400 cadeias de funis | **5,88 → 1,47 ms**, pico de 25 → 3 ms | você marca |
| DAB: mobs distantes pensam menos | 2000 mobs, sem jogadores (melhor caso) | **16,5 → 13,3 ms**, −22% de alocação | desligado |
| Template `lobby` | 2000 mobs e 100 cadeias de funis | **24,2 → 12,8 ms** (−47%) | desligado |
| Template `survival` | o mesmo | 24,2 → 17,8 a 20,3 ms | desligado |
| Redstone Alternate Current (do Paper) | 400 relógios de redstone | −16% | desligado |
| Comportamento dos mobs em lista plana | 2000 mobs | custo do laço de 3,6% → 2,2% da thread principal | ligado |
| Watchdog não gira mais à toa em ticks lentos | JFR | 3,6% → 0 das amostras de CPU | ligado |

### Memória

| Melhoria | Resultado | De fábrica |
|---|---|---|
| Modelos de estrutura sem uso saem da memória | **321 → 302 MB** vivos (−6%) | ligado |
| Menos objetos temporários em pathfinding, colisão e fluidos | pontos que somavam cerca de 8% da alocação amostrada eliminados | ligado |
| Textos repetidos guardados uma vez | −6 MB | nos scripts de início |
| Flags da JVM ajustadas | maior pausa do GC de 89 → 38 ms, total −21% (uma medição; tick médio igual) | nos scripts de início |

### Mundos no disco

| Melhoria | Resultado | De fábrica |
|---|---|---|
| Deflate reaproveitado (mesmo formato do Paper) | ler **−19%** de tempo | ligado |
| `zstd` com dicionário treinado no seu mundo | salvar **6,2×** e ler **2,7×** mais rápido, quase o mesmo tamanho | desligado |
| `zstd` nível 6 | **−10%** de tamanho, ainda 2× mais rápido para salvar | desligado |
| Arquivos `.dreg`, sem espaço vazio | **62 → 37 MiB (−40%)**; salvar −41% de tempo com zstd, ler +3 a 5% | desligado |
| Formato Lucid | salvar **5,6×** (2520 → 448 µs) e carregar **3,5×** (1101 → 318 µs) mais rápido que o Paper, com o arquivo e a luz | desligado |
| Camada fria para regiões paradas | 81,6 → 57,4 MB (−30%) | desligado |
| Não salvar luz e heightmaps | −18% por chunk; a luz é recalculada ao carregar | desligado |
| Podar chunks que ninguém visitou | 1979 de 15.671 chunks removidos no mundo de teste | desligado |
| Entidades enxutas | −4% depois de comprimido | desligado |

Dá para voltar ao formato do Paper quando quiser. Nos testes de ida e volta, os chunks não tocados saíram **idênticos byte a byte**.

### Ferramentas

| Ferramenta | Medido |
|---|---|
| Pré-geração com o servidor ligado | 100 a 125 chunks novos por segundo; com 900 mobs e um jogador, o tick médio não mudou |
| Reset de uma área de 2 milhões de posições | 4 ms se nada mudou; 30 ms para 15 mil blocos; 230 ms, divididos em 29 ticks, para 495 mil |
| Mundo em memória de 64 chunks | 7 a 36 ms para criar, cerca de 5 ms para remover, menos de 2 MB com os chunks descarregados |
| Ler um dado guardado em um bloco | 1,5 µs |
| Profiler gravando com tudo ligado | +2,3% de tick; nada quando parado |

<details>
<summary><b>Como foi medido, e o que não deu ganho</b></summary>

<br>

- As medições foram feitas em um computador com Windows, com os programas da pasta [`benchmark/`](benchmark/README.md). No Linux os números
  mudam: a compressão nativa, por exemplo, só existe lá e no macOS.
- Diferenças abaixo de uns 3% são tratadas como ruído. Os resultados brutos estão em [`benchmark/results`](benchmark/results).
- **Trocar as coleções do Java por FastUtil** (feito no jar, automaticamente) não mostrou ganho mensurável de CPU nem de memória.
- **A lista plana de comportamentos** reduz o custo do laço, mas não muda o tick médio de forma mensurável.
- **Entity tracker em várias threads e pathfinding assíncrono** ficaram de fora: pesavam menos de 3% e poderiam quebrar plugins.
- O status de cada ideia, inclusive as rejeitadas, está em [OPTIMIZATIONS.md](OPTIMIZATIONS.md).

</details>

## Recursos

### Templates
Escolha o tipo do servidor e ele desliga o que não usa. São 9 prontos: `vanilla`, `survival`, `performance`, `skyblock`, `prison`, `rankup`,
`creative`, `minigame` e `lobby`. Crie os seus, herde de outros, mude por mundo e recarregue sem reiniciar.
→ [TEMPLATES.md](TEMPLATES.md)

### Profiler
Um site servido pelo próprio servidor, com página ao vivo, histórico de 30 dias e diagnóstico em português.
- Mostra o que pesa: CPU por assunto, plugins, eventos, mobs, chunks, rede por jogador, memória e comandos.
- A **caixa-preta** grava sozinha os segundos antes de um lag, mesmo se o servidor travar.
- Testa uma configuração (atual → nova → nova → atual) e diz se a diferença é real.

→ [PROFILER.md](PROFILER.md)

### Áreas, minas e mundos em memória
- Salve uma área e volte a ela por comando, por tempo, por porcentagem quebrada ou quando esvaziar.
- Minas com sorteio de blocos, avisos antes do reset e reset que cresce aos poucos.
- Gire, espelhe, repita, aumente ou troque os materiais de um modelo.
- Crie cópias de mundo que vivem só na memória, para partidas e dungeons.

→ [MODELS.md](MODELS.md)

### Mundo e chunks
- Pré-geração que continua depois de reiniciar e recua quando há jogadores.
- Ver, regenerar (com desfazer), reiluminar e limpar chunks.
- Analisador de disco, no jogo ou em Python, para qualquer servidor Java.

→ [PREGEN.md](PREGEN.md) · [STORAGE.md](STORAGE.md)

### Rede e proteção
- Limite de KB/s por jogador, em que só os chunks esperam.
- Limites de partículas e sons, e nada de placar ou tab repetido.
- Conexões lentas não enchem a memória, e cada IP tem um limite de conexões.

→ [NETWORK.md](NETWORK.md)

## Começar

Ainda não há um jar pronto para baixar: compile o seu. Você precisa do **JDK 25**, do Git e de internet.

```bash
git clone https://github.com/uinnn/DreamServer.git
cd DreamServer
./gradlew applyPatches
./gradlew createPaperclipJar
```

O jar fica em `paper-server/build/libs/`, com o nome `paper-paperclip-*.jar`. Copie para a pasta do servidor, renomeie como preferir e use um
dos scripts de [`start-scripts/`](start-scripts), que já trazem as flags recomendadas da JVM.

**Vindo do Paper 26.3?** Faça um backup e troque o jar: mundos, plugins e configurações continuam os mesmos.

**Para voltar ao Paper:** se você ligou `zstd`, `.dreg` ou Lucid, converta os mundos de volta antes. O passo a passo está em
[STORAGE.md](STORAGE.md).

## Configurar

Tudo fica no `dream.yml`, criado na primeira vez que o servidor liga. Um bom começo para um servidor cheio:

```yaml
template: survival

overrides:
  network:
    send-together: true
    join-packets: true
    compress-once: true
    locator-bar:
      every-ticks: 1
    chunks:
      share: true
    slow:
      wait-over-kb: 1024
      drop-over-mb: 32
  paper-global:
    misc:
      compression-level: 4
```

O template `survival` liga o DAB: mobs longe de todos os jogadores pensam menos. Com `template: vanilla`, eles ficam como no Paper.

`/dream template reload` aplica na hora quase tudo; o console avisa o que precisa reiniciar. Em `chunks.share`, leia antes o cuidado com
plugins que alteram pacotes, em [NETWORK.md](NETWORK.md).

| Comando | Para quê |
|---|---|
| `/dream template` | templates e todas as configurações, com descrição |
| `/dream profiler` | gravar e abrir o profiler |
| `/dream network` | o que está ligado na rede e quanto economizou |
| `/dream model` e `/dream instance` | áreas, minas e mundos em memória |
| `/dream pregen` e `/dream chunk` | gerar e cuidar do terreno |
| `/dream disk` e `/dream region` | espaço em disco e formatos |
| `/dream decorate` e `/dream check` | blocos decorativos e dados de um bloco |

Permissão: `dreamserver.command.dream` (operadores).

## Para plugins

Plugins de Bukkit, Spigot e Paper usam a mesma API de sempre. Além dela, o DreamServer tem a sua, ainda experimental:

- **Dados em qualquer bloco**, até em uma pedra, que acompanham pistões e sobrevivem a reinícios.
- **Novos eventos** de combate com assistências, itens ganhos e perdidos, baús, blocos mudados com o autor, lag e muito mais.
- **Áreas, modelos e mundos em memória** pelo código.

```kotlin
val OWNER = DataTypes.key("meuplugin:dono", DataTypes.UUID)
DreamBlock.of(block)[OWNER] = player.uniqueId

@EventHandler
fun kill(e: PlayerKillPlayerEvent) {
    e.player.sendMessage(Component.text("Você matou ${e.victim.name} a ${e.distance.toInt()} blocos"))
}
```

Guia completo em [API.md](API.md). Um plugin que usa esta API não roda no Paper comum.

## Documentação

| | |
|---|---|
| [TEMPLATES.md](TEMPLATES.md) | tipos de servidor e todas as chaves |
| [NETWORK.md](NETWORK.md) | envio, compressão, limites e proteção |
| [STORAGE.md](STORAGE.md) | formatos de mundo, conversão e espaço em disco |
| [PROFILER.md](PROFILER.md) | o profiler e o que ele mede |
| [MODELS.md](MODELS.md) | áreas, minas e mundos em memória |
| [PREGEN.md](PREGEN.md) | pré-geração e ferramentas de chunk |
| [API.md](API.md) | dados em blocos e eventos para plugins |
| [OPTIMIZATIONS.md](OPTIMIZATIONS.md) | cada otimização, com o resultado |
| [benchmark/](benchmark/README.md) | como repetir as medições |
| [CONTRIBUTING.md](CONTRIBUTING.md) | como o código e os patches funcionam |

## Relação com o Paper

O DreamServer é um projeto independente, sem vínculo com a PaperMC. Ele está fixo no **Minecraft 26.3** e recebe as correções do Paper que
funcionam nessa versão. Se um problema só acontece no DreamServer, não o relate ao Paper.

Nada disto existiria sem o trabalho de [PaperMC](https://github.com/PaperMC/Paper), Spigot, CraftBukkit e Bukkit, e de projetos que o Paper
inclui, como Moonrise e as bibliotecas nativas do Velocity. Se o DreamServer ajuda você, considere [apoiar o Paper](https://papermc.io/sponsors).

## Licença

A mesma do Paper: GPLv3, com partes em MIT. Veja [LICENSE.md](LICENSE.md).
