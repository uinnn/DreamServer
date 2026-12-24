# Dream Profiler

Profiler próprio do DreamServer (o Spark continua disponível): coleta, relatórios, caixa-preta de lag, painel ao vivo e
histórico, num site servido pelo próprio servidor.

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
- `/dream profiler memory [minutos]`: análise de memória (padrão 3 min), com uma pausa curta no começo e outra no fim.
- Relatórios em `profiler/<id>.json.gz` (os 30 mais novos ficam; `profiler.keep-reports`).
- O token de acesso fica em `profiler/.token`; apague o arquivo para gerar outro.

### Gravação automática
O profiler começa a gravar quando o servidor liga, sem comando nenhum: amostras de CPU a cada 20 ms, ticks, memória e travadas.
`/dream profiler open` salva o que foi gravado até ali e mostra o link. A cada 30 minutos um relatório é fechado e outro começa; com o
servidor vazio, nada é salvo. Uma gravação com `start` pausa a automática, que volta depois.
```yaml
overrides:
  profiler:
    background:
      enabled: true            # padrão true
      minutes: 30
      keep-reports: 12         # os relatórios terminam em -bg e não contam em profiler.keep-reports
      sample-interval-ms: 20
      exact: false             # true mede também mobs, chunks, plugins e pacotes (uns 2% a mais)
```

### Desligar o Spark
O Spark do Paper também grava sozinho desde o início. Para ficar só com o Dream Profiler:
```yaml
overrides:
  profiler:
    spark: false               # padrão true; precisa reiniciar
```
O `/spark` deixa de existir, e plugins que leem dados do Spark param de recebê-los. Vale também o `spark.enabled` do
`paper-global.yml`: o Spark só liga se os dois permitirem.

### Host sem porta extra
O site pode abrir na própria porta do jogo. `bind` e `port` deixam de valer e nenhuma outra porta fica aberta:
```yaml
overrides:
  profiler:
    web:
      enabled: true
      game-port: true      # padrão false; precisa reiniciar
```
Use `/dream profiler open`: o link sai com o **IP numérico e a porta deste servidor**, mesmo que você tenha entrado por um proxy. Pelo
console o link aparece por extenso; ele leva o token, então não publique o log com ele.

O IP vem de `server-ip`, do painel da host (`SERVER_IP`) ou da placa de rede. Se nenhum for público, o servidor pergunta ao iniciar a um
serviço que só responde qual é o IP de quem chama (`checkip.amazonaws.com`, depois `api.ipify.org`). Com `public-url` definido, vale o
que você escreveu e nada é perguntado.

- Os primeiros bytes da conexão dizem se é um navegador ou o jogo. Quem joga não é afetado.
- O servidor só atende as páginas do profiler (`/`, `/api/` e os arquivos do site). Qualquer outro pedido segue para os plugins que
  também usam esta porta, como a hospedagem do resource pack.
- Não funciona se a host só deixar passar o protocolo do Minecraft, se um firewall só aceitar conexões do proxy ou com
  `proxy-protocol` ligado.
- A conexão é `http`, sem criptografia. No máximo 64 ao mesmo tempo, e elas contam em `network.per-address`.

Conferido com 10 bots jogando, ViaVersion e packetevents: site, gravação, lista de servidores e jogo na mesma porta, sem quedas.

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
- **Para onde vai a CPU**: barras que se abrem (área → assunto → método), com explicação em português de cada assunto e
  método, quem chama, como reduzir e o ajuste que ajuda. Filtro por thread e por plugin (só as pilhas que passam por
  ele; as porcentagens continuam sendo da thread inteira). O assunto vem da chamada conhecida mais profunda da pilha e
  fica em `profiler-web/explain.js`; código sem explicação própria é descrito de forma geral
- **Trecho de tempo** na aba CPU: arraste no gráfico, digite os segundos ou use "Pior momento". Cada thread guarda
  `at` (décimos de segundo desde o início, em diferenças) e `leaf` (nó da árvore) de cada amostra; em um teste de 53 s
  isso aumentou o arquivo em 3%. Relatórios antigos não têm esses campos e mostram só a gravação inteira
- **Comparar com** outra gravação na aba CPU: por assunto e por método, em ms por tick estimados (parte das amostras ×
  tempo médio do tick). Diferença menor que duas vezes o erro da amostragem aparece como "ruído"
- **Copiar para o autor**: com um plugin escolhido, um texto em inglês ou português com custo, eventos e tarefas medidos,
  caminho mais pesado e métodos. Não leva nomes de jogadores, mundos nem coordenadas
- **Tempo por plugin e componente:** cada amostra vai para o plugin mais fundo na pilha; sem plugin, para o dono do
  código (biblioteca como fastutil conta para quem a chamou).
- **Picos de lag:** cada tick acima de 50 ms abre uma página com os ticks em volta, GC por perto, entidades/heap no
  momento, o caminho dominante da thread principal e as barras e a árvore só das amostras daquele tick (o servidor guarda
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
- **Mapa:** custo por chunk pintado sobre o terreno real (fase 6).
- **Plugins:** tempo exato de cada listener síncrono (plugin, evento, classe, prioridade, chamadas, pior chamada) e
  de cada tarefa síncrona do scheduler.
- **Chunks:** ler do disco, interpretar o NBT, montar, copiar para salvar, gerar NBT, comprimir e gravar (média, pior e
  total, todas as threads; inclui os arquivos de entidades e de pontos de interesse).
- **Amostragem:** a medição exata roda em 1 tick a cada `profiler.instrument-every` (padrão 4) e as médias por tick
  são calculadas sobre os ticks medidos; a leitura/gravação de chunks é medida sempre.
- **Segurança:** qualquer erro dentro da medição a desliga para a sessão e vai para o log, sem chegar ao jogo.
- O diagnóstico ganhou regras com esses dados: tipo de entidade ou block entity pesado (com solução por tipo),
  chunk sozinho pesado, plugin pesado (medição exata) e leitura/montagem de chunks lenta.

## Caixa-preta de lag (fase 4)
Gravação leve que só lembra os últimos segundos e escreve um relatório sozinha quando o servidor trava.
```yaml
overrides:
  profiler:
    black-box:
      enabled: true          # padrão false
      spike-ms: 200          # um tick deste tamanho dispara (0 = não)
      low-tps: 15            # TPS abaixo disto por low-tps-seconds (10) seguidos dispara (0 = não)
      freeze-seconds: 10     # servidor preso num tick: grava sem esperar o tick acabar (0 = não)
      seconds-before: 60     # quanto guarda de antes do lag
      seconds-after: 10      # quanto grava depois
      deep: true             # se o lag continuar, mede entidades/chunks/plugins com exatidão até fechar
      cooldown-minutes: 10   # intervalo mínimo entre relatórios
      keep-reports: 20       # limite separado dos relatórios manuais
      notify: true           # avisa no chat quem tem dreamserver.command.dream, com o link
```
- Os relatórios se chamam `<data>-<hora>-auto` e abrem com o motivo e um link para o tick que disparou.
- O primeiro minuto depois do boot não dispara; pausas do servidor sem jogadores não contam como lag.
- O congelamento é visto por outra thread e ignora o primeiro minuto e o intervalo mínimo: o relatório existe mesmo
  que o watchdog derrube o servidor depois.
- Leve: ticks, dados por segundo, GC, travas acima de 20 ms e amostras de CPU a cada 20 ms. Não mede alocação.
- Durante uma gravação manual a caixa-preta não dispara por pico nem por TPS.
- **Testado:** pico de 2,6 s, TPS em 1,3 e servidor congelado 11 s (relatório gravado com ele ainda preso).

## Painel ao vivo, histórico e tendências (fase 5)
```yaml
overrides:
  profiler:
    web:
      enabled: true
      controls: true     # padrão false: botões de iniciar/parar gravação no site (quem tem o link pode usar)
    history:
      enabled: true      # padrão false
      days: 30
```
- **Ao vivo** (`#/live`): TPS, MSPT, heap, CPU, jogadores, entidades e chunks a cada segundo (gráficos dos últimos
  5 min), estado da gravação e da caixa-preta, últimos lags gravados. Mostra também servidor pausado, preso num tick
  ou fora do ar. Só consulta o servidor com a página aberta e visível.
- **Controles:** `POST /api/control/start|stop`, só com o token no cabeçalho `X-Dream-Token` (um link ou formulário de
  outro site não consegue enviar) e com `controls: true`.
- **Histórico** (`#/history/1|7|30`): uma linha por minuto em `profiler/history/<dia UTC>.csv` (cerca de 3 MB em 30
  dias) e eventos em `events.jsonl`: início, desligamento, queda, plugins, configurações, template, versão, Java e lags
  da caixa-preta, marcados nos gráficos. Uma linha cortada por uma queda não estraga as seguintes.
- **Queda** = o servidor voltou sem ter sido desligado pelo `stop` (inclui fechar a janela ou faltar luz).
- **Tendências** (`profiler-web/trends.js`):
  - memória que só cresce dentro da mesma execução (mínimo de cada hora, 7 h ou mais);
  - semana atual contra a anterior;
  - lag no mesmo horário (3 dias ou mais);
  - antes e depois de mudanças de plugin, configuração ou versão;
  - quedas nos últimos 7 dias.
  MSPT só é comparado entre momentos com o mesmo número de jogadores.
- O custo no servidor não foi medido à parte: são somas por tick e uma contagem de entidades por segundo, com os
  arquivos gravados por outra thread.

## Rede, IA, geração, memória e ajustes (fase 6)
**O que passou a ser medido durante uma gravação:**
- **Rede por jogador:** pacotes e bytes nos dois sentidos, por tipo de pacote, e ping médio e pior. Os tamanhos são os
  do pacote antes da compressão. Conexões sem jogador (lista de servidores, login) aparecem juntas.
- **IA dos mobs:** tempo de cada objetivo, comportamento e sensor por tipo de mob, separando "decidir" (verificar se
  deve rodar) de "agir", e o cálculo de caminhos. Medida em metade dos ticks amostrados, por ser a medição mais cara. O
  cálculo de caminhos acontece dentro das tarefas, então não é somado de novo.
- **Geração de chunks:** cada etapa (estruturas, biomas, terreno, decoração, luz...) e quais chunks nasceram. O tempo
  inclui esperar uma thread livre.
- **Plugins fora da thread principal:** eventos e tarefas assíncronas (Bukkit e `AsyncScheduler`), com o tempo de CPU
  separado do tempo de espera. Tarefas dos agendadores global e de entidade também contam.
- **Terreno:** o servidor desenha os chunks carregados com as cores do item mapa, poucos por vez entre os ticks, depois
  que a gravação acaba (até 4096 por mundo e 20 s). Um chunk descarregado antes do fim fica sem terreno.

**Análise de memória** (`/dream profiler memory` ou o botão em Ao vivo): conta os objetos vivos de cada classe duas
vezes e usa o `OldObjectSample` do JFR para achar quem segura os criados no intervalo, com o caminho de referências.
Nunca roda sozinha: cada contagem pausa o servidor (0,9 e 1,8 s num heap de 3 GB com 1 GB vivo). O tamanho por plugin só
conta as classes do próprio plugin. Vazamentos lentos pedem mais minutos.

**Ajustes pelo site** (`profiler.web.edit: true`, padrão false): o diagnóstico sugere configurações com botão de
aplicar, e a página Ajustes mostra todas com o valor atual. Regras do servidor (`SiteTuning.java`):
- só as 32 configurações de desempenho listadas, só com valores válidos; nada de armazenamento nem do próprio site;
- vão para `overrides` no dream.yml e valem na hora; se o servidor não aceitar o valor, o anterior volta;
- toda mudança fica em `profiler/tuning.json` e pode ser desfeita, a não ser que alguém tenha mexido nela depois.

**Site:** cada assunto tem sua aba (menu lateral no computador, faixa no celular). Busca em todo o relatório com `/`,
cursor sincronizado entre os gráficos, nota de saúde (100 menos 18 por problema grave e 7 por aviso), "marcar como
visto" (guardado no navegador) e resumo para colar no chat. Arquivos: `report.js` (abas), `map.js`, `charts.js`,
`bars.js` (barras que se abrem), `stacks.js` (amostras de CPU), `explain.js`, `explain-panel.js`, `cpu.js`, `author.js`,
`memory.js`, `compare.js`, `tuning.js`, `net.js`, `util.js`.

## Custo medido
**Fase 6**, com todas as medições novas, 2000 mobs + 50 cadeias de hoppers, carga estável, oito rodadas alternadas:
desligado 7,00 ms, gravando 7,16 ms: **+2,3% ± 1,2** (cerca de 0,16 ms por tick). Nada quando não grava.

Fase 4, 2000 mobs + 50 cadeias de hoppers, seis rodadas alternando os três modos no mesmo servidor:
desligado 9,6 ms, caixa-preta 9,0 ms (−5% ± 3,5), gravação manual 9,7 ms (0% ± 2,6). **O custo ficou abaixo do ruído
do teste (cerca de 3%)**; não dá para afirmar um número menor. A carga caiu quase pela metade no meio do teste (itens
sumindo). A gravação manual deixou de percorrer a pilha nas amostras de alocação, que só usam a classe e a thread.

Fases anteriores:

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

## Eventos, plugins e relatório para IA

- **Aba Eventos**: pesquisa por nome (`BlockPlaceEvent`, `player move`), em português ("quebrar bloco") ou por plugin. Cada
  evento tem página própria: o que é, custo, vezes por segundo, quanto é cancelado e por quem, quem dispara (o código e o
  plugin mais próximo na pilha) e os ouvintes na ordem em que rodam, com o método. Mostra também quem está registrado e não rodou.
- **Página do plugin**: descrição, autores, dependências, comandos, escutas, tarefas agendadas, chunks que mantém
  carregados, o que fez (do mais caro ao mais barato), custo por segundo, CPU por assunto, eventos que provoca e threads.
- **Relatório para IA**: um texto com o pedido, faixas do que é normal, diagnóstico, CPU por assunto, entidades, plugins,
  eventos, picos e as configurações que podem ser mudadas. Sem nomes de jogadores, mundos e coordenadas, a não ser que se marque.
  A opção **completo** (`ai-full.js`) leva todas as threads com todos os métodos, a árvore de chamadas a partir de 1% e as listas inteiras.
  Fica grande: baixe o `.md` e anexe. O que ainda falta está no JSON do botão Exportar.
- **Como é medido**: `EventStats` conta os eventos dos ticks medidos; a pilha de quem disparou é lida nas 8 primeiras vezes
  e depois em 1 de cada 64. O tempo de um ouvinte ou tarefa é próprio: o que rodou dentro dele conta só para quem rodou.
- **Qual tick é medido** é sorteado dentro de cada grupo de `profiler.instrument-every`. Antes era sempre o mesmo da
  sequência, e uma tarefa que roda a cada 20 ticks aparecia sempre ou nunca.

## Comandos, esperas, jogadores e planejamento

- **Comandos** (`CommandStats`): todos os comandos da gravação, por plugin e por quem usou. Só o nome é guardado. Um nome
  que não existe vira "?", porque pode ser uma senha digitada errado. A árvore do tick também não guarda mais o texto.
- **Esperas no tick** (`BlockingStats`): eventos do JFR em que a thread principal parou por arquivo, rede, `Thread.sleep` ou
  outra thread, a partir de 1 ms (20 ms ao esperar outra thread). SQLite usa código nativo e não aparece.
- **Jogadores**: o custo de cada chunk é dividido entre quem passou a até `simulation-distance + 1` chunks dele, pelo tempo
  que ficou ali (`trail` em `NetworkStats`). Só mobs e blocos com função entram na conta.
- **Textos e menus**: placeholders, placares, menus e textos, pelas amostras de CPU; pacotes por jogador.
- **Testar um ajuste** (`Plans`): quatro etapas, atual → novo → novo → atual, com 10 s para assentar a cada troca. O
  resultado só conta quando a diferença passa de 3% e de duas vezes o erro. O valor antigo sempre volta.
- **Perfis por horário**: dias, horário do servidor e, se quiser, um mínimo de jogadores. Testes e perfis usam valores
  temporários (`TemplateManager.temporary`) que nunca vão para o dream.yml: uma queda não deixa nada mudado.
- **Metas, resumo da semana e simulador de jogadores** (`planning.js`): usam o histórico. O histórico ganhou a coluna `p99`.
  O simulador traça uma reta do tempo do tick pelo número de jogadores e precisa de 3 quantidades diferentes; sem isso, usa
  uma gravação e avisa que a estimativa é fraca.
- Tudo fica em `profiler/plans.json` e só pode ser mudado com `profiler.web.edit` ligado. Sem perfil nem teste, nada roda.

## Módulos de plugins

Um plugin pode pôr as próprias medidas no relatório, com o significado delas. Aparecem na aba **Módulos**, no Diagnóstico, na busca e
no **Relatório para IA**.

```java
ProfilerModule module = ProfilerModule.register(plugin, "loja", "Loja")
    .about("Lojas de jogadores com banco de dados.")
    .per("buscas", "busca")                                   // os tempos aparecem também por busca
    .explain("procurar", "Procura as ofertas na memória.", "até 1 ms", "Diminua search.max-results.")
    .warnAbove("procurar", 5, "Diminua search.max-results.")  // média em ms; vira aviso no Diagnóstico
    .context(() -> Map.of("ofertas", offers.size()))          // lido ao gravar o relatório, em qualquer thread
    .gauge("fila", "itens", () -> queue.size())               // lido a cada segundo, na thread principal
    .cpu("Banco de dados", "com.exemplo.loja.db");            // amostras de CPU que passam por este código

module.count("buscas", 1);
module.push("procurar");                                      // etapas podem ficar uma dentro da outra
try { ... } finally { module.pop("procurar"); }
module.group("categoria", "armas", nanos);                    // tempo dividido por outra coisa
```

- **O que cada gravação tem:** contexto, `gauge` e `cpu` em gravações manuais e automáticas. Etapas, contadores e grupos só com medição
  exata (`/dream profiler start`, ou `profiler.background.exact: true`). A caixa-preta não lê `gauge`.
- **Threads:** as marcas podem vir de qualquer uma; cada thread soma na própria árvore e tudo é juntado no fim.
- **Limites:** 512 nomes de etapa por módulo e thread, 32 níveis; o que passar vai para "(outros)". Nomes devem ser poucos e fixos.
- **Erros:** uma exceção em `context` ou `gauge` desliga só aquele módulo, com aviso no log e no relatório. Um `push` sem `pop` (exceção no
  meio) não estraga as etapas seguintes.
- **Paper comum:** a classe não existe. Procure com `Class.forName("com.dreamserver.api.profiler.ProfilerModule")` e deixe o código que a usa
  numa classe separada.
- **Compilar:** o pacote `com.dreamserver.api.profiler` não depende do resto da API do DreamServer, então um jar só com ele basta.
- Não ponha nomes de jogadores, coordenadas nem senhas nos textos: o relatório é feito para ser compartilhado.

**Terra (geração de mundo):** o fork da Vernearth registra o módulo `terra`, em cima das marcas que o Terra já tinha: terreno, fórmulas de
ruído, cada etapa de decoração, cada feature e script, por chunk e por bioma, mais a CPU por parte do código. As fórmulas rodam vezes
demais para cronometrar uma a uma, por isso aparecem pelas amostras de CPU.

**Custo das marcas** (5 threads ao mesmo tempo, cinco rodadas, máquina em uso): 5 a 24 ns cada par `push`/`pop` sem gravação e 217 a 568 ns
gravando. O Terra faz uns 6.000 pares por chunk no pack Palecrest, quase todos de features testadas em cada coluna: até 0,14 ms por chunk
sem gravação e 1,3 a 3,4 ms gravando, em chunks de uns 50 ms (**estimativa de 3% a 6%, só enquanto grava**). A comparação direta (gerar 1.680
chunks, quatro rodadas de cada lado) não serviu: variou de 12% a 30% entre rodadas iguais, mais que o efeito.
