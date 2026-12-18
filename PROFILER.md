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

## Custo medido
2000 mobs + 50 cadeias de hoppers, MSPT médio de 1 min, alternando duas vezes:
desligado 12,2 / 12,6 ms, gravando 13,0 / 12,8 ms (**≈ +4%** enquanto grava; **0** quando não grava).
A meta é < 1%: reduzir na fase 3. Gravar o relatório roda fora da thread do servidor.

## Formato (versão 1)
JSON comprimido com gzip, enviado ao navegador como está (`Content-Encoding: gzip`). Campos em
`ReportWriter.java`; o visualizador é `profiler-web/` (HTML/CSS/JS sem dependências, cores do projeto SFTP,
tema claro e escuro).
