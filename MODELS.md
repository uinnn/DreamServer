# Modelos e reset de área

Uma área do mundo é salva uma vez e volta a ficar como estava quando você quiser. Serve para minas, arenas, spawn, dungeons e eventos.
Não faz nada até você usar o comando.

```
/dream model pos1                       # olhe para um canto
/dream model pos2                       # olhe para o outro
/dream model save mina                  # salva (acrescente "entities" para incluir entidades)
/dream model reset mina                 # volta ao modelo
/dream model place mina mina2           # uma cópia onde você está (canto de menor x, y, z)
/dream model update mina                # salva de novo como está agora (a versão anterior fica em .nbt.bak)
/dream model list | forget <área> | delete <modelo>
```
Do console: `/dream model save mina x1 y1 z1 x2 y2 z2 world [entities]` e `/dream model place mina mina2 x y z world`.

## Como o reset funciona
- **Só o que mudou.** Chunks sem mudança desde o último reset são pulados; nos outros, só os blocos diferentes são trocados.
  `full` confere todos, para o caso de um plugin ter mexido no chunk sem avisar o servidor.
- **Aos poucos.** Usa até `areas.reset-ms-per-tick` (8 ms) por tick. `now` faz tudo em um tick só.
- **Volta:** blocos, baús com os itens do modelo, placas e outros blocos com dados. Itens, XP e flechas no chão somem. Água, lava, fogo e redstone
  agendados param. Com `entities`, todas as entidades da área são trocadas pelas do modelo; sem, ficam como estão.
- **Jogadores** continuam na área; quem ficar dentro de um bloco vai para a superfície.
- **Não volta:** biomas e dados que plugins guardam por fora (proteções, hologramas).
- Água de fora da área pode entrar pela borda, como em qualquer lugar do mundo.

`place` troca o que havia no lugar; `/dream chunk undo` desfaz a colocação. Limite de 1024 chunks por modelo.
Os arquivos ficam em `dream-models/`. Um modelo só abre na versão do Minecraft em que foi salvo.

## Medido
Área de 128 × 121 × 128 (2 milhões de posições, 64 chunks), terreno natural, sem jogadores por perto:

| Situação | Blocos trocados | Tempo |
|---|---|---|
| Nada mudou | 0 | 4 ms |
| Um buraco | 15 mil | 30 ms em 4 ticks |
| Tudo apagado | 495 mil | 230 ms em 29 ticks (1,5 s) |
| Tudo apagado, `now` | 495 mil | 211 ms em 1 tick |

O arquivo ficou com 94 KB. Depois do reset, cada jogador por perto ainda precisa receber os chunks alterados.
