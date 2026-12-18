# Dream Profiler

Profiler próprio do DreamServer (o Spark continua disponível). Fase 1: coleta, relatório e visualizador web
servido pelo próprio servidor.

## Uso
```yaml
# dream.yml
overrides:
  profiler:
    web:
      enabled: true        # padrão false
      bind: 127.0.0.1      # 0.0.0.0 para acessar de fora (o link leva um token de acesso)
      port: 8770
```
- `/dream profiler start [minutos]`, `stop`, `status`, `open` (link clicável para o relatório).
- Relatórios em `profiler/<id>.json.gz` (os 30 mais novos ficam; `profiler.keep-reports`).
- O token de acesso fica em `profiler/.token`; apague o arquivo para gerar outro.

## O que coleta
- **CPU:** amostras de pilha do JFR a cada 10 ms (`profiler.sample-interval-ms`), agregadas por grupo de thread
  numa árvore de chamadas em arrays planos (memória não cresce com o tempo).
- **Ticks:** a duração de cada tick (gancho no fim do tick), percentis, histograma e picos acima de 50 ms.
- **Por segundo:** TPS, MSPT médio/máximo, heap usado/reservado, CPU do processo e da máquina, jogadores,
  entidades, chunks e pausas do GC.
- **Memória:** alocações por classe e por thread (amostradas pelo JFR), coletas do GC com causa e pausas.
- **Travas:** esperas por monitores acima de 5 ms.
- **Contexto:** versão, Java, SO, núcleos, RAM, flags da JVM (valores sensíveis escondidos), plugins, mundos, template.

## Visualizador (fase 2)
- **Diagnóstico** no topo: regras sobre o relatório (`profiler-web/diagnose.js`) com gravidade, evidência e solução
  apontando a configuração certa (dream.yml, Paper, spigot.yml, flags da JVM). Cobre ticks, picos, GC, heap, flags,
  CPU, distâncias, plugins pesados e pontos quentes conhecidos (hoppers, pathfinding, redstone, luz, geração...).
- **Flame graph** em canvas: zoom por clique, busca, visão de cima para baixo e de baixo para cima, cores por dono
  (Minecraft, Paper, DreamServer, Java, cada plugin em tom quente).
- **Tempo por plugin e componente:** cada amostra vai para o plugin mais fundo na pilha; sem plugin, para o dono do
  código (biblioteca como fastutil conta para quem a chamou).
- **Picos de lag:** cada tick acima de 50 ms abre uma página com os ticks em volta, GC por perto, entidades/heap no
  momento, o caminho dominante da thread principal e um flame graph só das amostras daquele tick (o servidor guarda
  as amostras dos 300 maiores picos).
- **Comparar** dois relatórios (marque dois na lista): métricas com diferença em %, plugins e métodos que mudaram.
- Exportar JSON, links diretos para cada seção (`#/r/<id>/cpu`), layout para celular, tema claro/escuro.
- CPU: em máquinas com os contadores de desempenho do Windows quebrados (Java devolve -1), a CPU do processo é
  calculada pelo tempo de CPU; a da máquina aparece como indisponível.

## Medição exata dentro do servidor (fase 3)
Ligada por padrão durante uma sessão (`profiler.instrument: true`); custo zero sem sessão (cada gancho lê um campo).
- **Etapas do tick:** as zonas que o próprio Minecraft marca (mundos, entidades, chunks, block entities, rede,
  comandos...) até `profiler.stage-depth` níveis (padrão 7).
- **Entidades e block entities:** tempo por tipo e por objeto, com coordenadas (top 150 por mundo) e botão que copia
  o `/tp`.
- **Mapa de calor:** custo de tick por chunk (entidades + block entities), clique copia o `/tp`.
- **Plugins:** tempo exato de cada listener síncrono (plugin, evento, classe, prioridade, chamadas, pior chamada) e
  de cada tarefa síncrona do scheduler.
- **Chunks:** ler, montar, copiar para salvar, gerar NBT, comprimir e gravar (média, pior e total, todas as threads).
- **Amostragem:** a medição exata roda em 1 tick a cada `profiler.instrument-every` (padrão 4) e as médias por tick
  são calculadas sobre os ticks medidos; a leitura/gravação de chunks é medida sempre.
- **Segurança:** qualquer erro dentro da medição a desliga para a sessão e vai para o log, sem chegar ao jogo.
- O diagnóstico ganhou regras com esses dados: tipo de entidade ou block entity pesado (com solução por tipo),
  chunk sozinho pesado, plugin pesado (medição exata) e leitura/montagem de chunks lenta.

## Custo medido
2000 mobs + 50 cadeias de hoppers, MSPT médio de 1 min, alternando desligado e gravando duas vezes:
- Fase 1 (só JFR): 12,2 / 12,6 → 13,0 / 12,8 ms (≈ +4%).
- Fase 3, tudo ligado, medição exata em todo tick: +80% no primeiro protótipo, +18% depois de tirar buscas por
  entidade; com 1 tick a cada 4 (padrão): **15,0 → 15,75 ms (≈ +5%)**; com amostra de CPU a cada 20 ms: +7% (dentro
  do ruído, ficou 10 ms).
- **0** quando não grava. Gravar o relatório roda fora da thread do servidor.

## Formato (versão 1)
JSON comprimido com gzip, enviado ao navegador como está (`Content-Encoding: gzip`). Campos em
`ReportWriter.java`; o visualizador é `profiler-web/` (HTML/CSS/JS sem dependências, cores do projeto SFTP,
tema claro e escuro).
