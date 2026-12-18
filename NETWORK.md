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
