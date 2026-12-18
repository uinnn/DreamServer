# Rede

Tudo aqui vem desligado. `/dream network` mostra o que está valendo; `/dream network bench` compara os níveis de compressão
nos chunks carregados do seu mundo.

```yaml
# dream.yml
overrides:
  network:
    uncompressed-for: loopback   # padrão none
    entities:
      far-distance: 32           # padrão 0 (desligado)
      far-factor: 2
    chunks:
      look-first: true           # padrão false
  paper-global:
    misc:
      compression-level: 4       # padrão do Paper: 6
```
Mude e rode `/dream template reload`. A compressão vale para quem entrar depois.

## Compressão
Nas gravações do profiler, mais de 99% dos bytes enviados são chunks. Medido em 64 chunks reais (47 KB cada, Java no Windows):

| Nível | Tamanho | Tempo por chunk |
|---|---|---|
| 1 | 8,9 KB | 0,58 ms |
| 3 | 8,4 KB | 0,83 ms |
| **4** | **7,8 KB (+4%)** | **0,95 ms (−54%)** |
| 6 (padrão) | 7,5 KB | 2,05 ms |
| 9 | 7,4 KB | 16,7 ms |

No Linux o servidor usa a libdeflate, que é mais rápida: rode o `bench` lá antes de escolher. A compressão roda nas threads
de rede, não no tick.

`uncompressed-for` deixa de comprimir conexões que não ganham nada com isso: `loopback` (proxy na mesma máquina) ou `private`
(também a rede local). O proxy continua comprimindo para os jogadores. Vale o endereço do socket, não o que o proxy repassa.

## Mobs distantes
Mobs a mais de `far-distance` blocos de todos os jogadores que os veem, ou que ninguém vê, são enviados `far-factor` vezes menos.
O próximo pacote leva o movimento inteiro, então a posição nunca fica errada; de longe, o andar fica um pouco menos liso.
Dano, saltos e mudanças de aparência saem na hora. Jogadores, montarias, quem está montado e o dragão não mudam.

Conferido com 100 mobs a mais de 28 blocos de um jogador: 366 → 164 pacotes pequenos por segundo, e de volta a 324 ao desligar.

## Chunks para onde o jogador olha
Com `look-first`, o que está atrás conta como até duas vezes mais longe na fila de carregar, gerar e enviar. Os chunks a até 3 de
distância vêm sempre primeiro. A fila é refeita quando o jogador gira mais de 30 graus. Não economiza banda.

Conferido: os mesmos 473 chunks chegam; entre os 80 primeiros, os da frente passaram de 47% para 76%.

## Chunks compartilhados entre jogadores
```yaml
overrides:
  network:
    chunks:
      share: true          # padrão false
      share-seconds: 30    # por quanto tempo um pacote fica guardado
      share-mb: 64         # limite dos comprimidos; os montados usam até outro tanto
```
Jogadores que precisam do mesmo chunk, sem mudanças, recebem o mesmo pacote: montado e comprimido uma vez só. Ajuda quando há
gente junta (spawn, eventos, minas). Com um jogador só, nada é guardado. `/dream network` mostra quanto foi reaproveitado.

- **Nunca sai um chunk antigo:** blocos, biomas, luz e blocos com dados (baús, placas) contam cada mudança do chunk, e o pacote só
  serve enquanto a conta é a mesma. Plugins que escrevem direto no chunk sem avisar o servidor só aparecem no pacote depois de
  um refresh do chunk ou de `share-seconds`.
- **Anti-xray:** pacotes modificados por ele nunca são guardados, porque dependem dos chunks vizinhos. A parte comprimida ainda é
  reaproveitada quando o conteúdo é idêntico, byte a byte. O mesmo vale para o que o ViaVersion traduz.
- **Plugins que alteram o objeto do pacote para um jogador só** (alguns usos de ProtocolLib) afetariam os outros: deixe desligado.

Conferido: depois de mudar blocos, luz, bioma e uma placa, o jogador seguinte recebeu 460 chunks do cache e 13 refeitos, exatamente os
que mudaram; os 473 eram iguais, byte a byte, aos montados com o cache desligado. O mesmo com o anti-xray ligado.

## Limite de banda por jogador
```yaml
overrides:
  network:
    max-kb-per-second: 1000   # padrão 0 (sem limite); mínimo 32
```
Conta os bytes reais, já comprimidos. Quando o limite estoura, **só os chunks esperam**: movimento, combate, chat e o resto são
contados, mas nunca atrasam. É uma média: um segundo isolado pode passar um pouco.

Conferido com limite de 256 ao entrar no servidor: os mesmos 473 chunks em 14 s em vez de 7 s, em média perto de 256 KB/s (o pior
segundo teve 429), e o chat levou 15 ms com e sem o limite.

## Partículas e sons
```yaml
overrides:
  network:
    particles:
      max-per-tick: 100   # padrão 0 (sem limite)
    sounds:
      max-per-tick: 20    # padrão 0 (sem limite)
      skip-same: true     # padrão false
```
Por jogador e por tick; o que passa do limite não é enviado. `skip-same` corta o mesmo som repetido no mesmo tick e lugar (2 blocos),
como uma granja cheia. Música, jukebox, voz e sons de interface sempre tocam. O limite vale para partículas de plugins também:
efeitos grandes perdem o que passar dele.

## Placar e tab só com o que mudou
```yaml
overrides:
  network:
    skip-unchanged: true   # padrão false
```
Muitos plugins reenviam prefixo, título e cabeçalho do tab várias vezes por segundo sem mudar nada. Essas repetições não são mais
enviadas: placar, times, cabeçalho e rodapé do tab, nome, ordem, ping e modo de jogo na lista. Trocar de mundo ou de idioma recomeça do zero.
A bossbar e os pontos do placar já só são enviados pelo jogo quando mudam.

Conferido: 1200 mudanças aleatórias de placar, times e tab, com remoções e recriações; a tela do jogador foi igual em todos os passos
com e sem a opção. **Cuidado:** plugins que escrevem pacotes direto na conexão (PacketEvents e parecidos) não passam por aqui. Se um
deles mudar o mesmo placar que outro plugin controla pela API, deixe desligado.

`/dream network` mostra quanto foi cortado de cada tipo.

## Por que os chunks não são montados em outra thread
Montar um chunk custa cerca de 0,03 ms depois de aquecido. Era 0,04 ms: os números de 8 bytes agora são copiados de uma vez, com
os mesmos bytes, sempre. Para usar outra thread seria preciso copiar os blocos antes, o que custa quase o mesmo. O que pesa de
verdade, a compressão (1 a 2 ms por chunk), já roda fora da thread principal.
