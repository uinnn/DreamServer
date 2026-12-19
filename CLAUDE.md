# DreamServer

DreamServer é um fork do [Paper](https://github.com/PaperMC/Paper) com melhorias próprias.

## Regra 1 — Acompanhar sempre o upstream (Paper)
- **Esta é a branch `ver/26.3`: Minecraft 26.3.** A `main` continua na 26.4. Não mescle a `main` aqui nem esta branch na `main`.
- Todo commit novo de `upstream/ver/26.3` deve entrar aqui. Antes de qualquer trabalho: `git fetch upstream` e
  `git merge upstream/ver/26.3`. Resolva conflitos preservando a mudança do Paper e reaplicando a do DreamServer por cima.
- Melhorias novas feitas na `main` vêm com `git cherry-pick -x`, ajustadas ao código da 26.3.
- Não mesclar commits do Paper que mudem `mcVersion`.
- Remotes: `origin` = github.com/uinnn/DreamServer, `upstream` = github.com/PaperMC/Paper.
- O `.github/workflows/sync-upstream.yml` desta branch mescla `upstream/ver/26.3`, mas o GitHub só agenda workflows da `main`: rode-o à mão escolhendo esta branch.

## Regra 2 — Compatibilidade total
- Se funciona no Paper, tem que funcionar no DreamServer: não quebrar API, pacotes (`io.papermc.*`, `org.bukkit.*`), comportamento vanilla nem plugins.
- `ServerBuildInfo.isBrandCompatible(papermc:paper)` continua retornando `true`.

## Regra 3 — Diffs pequenos para facilitar merges
- Não renomear pacotes, classes nem módulos do Paper. Mudar só o necessário.
- Marcar toda alteração em arquivo do Paper com o comentário `// DreamServer - <motivo>` (mesmo padrão de `// Paper - ...`).
- Código novo do DreamServer fica, sempre que possível, em arquivos/pacotes próprios.

## Commits
- Mensagens, branches e PRs em inglês.

## Regra 4 — Desempenho se prova com números
- Todo patch de desempenho/memória precisa de antes/depois com `benchmark/benchmark.py` + `benchmark/compare.py` (ver `benchmark/README.md`).
- Mudanças abaixo de ~3% são ruído; rode cada lado pelo menos duas vezes.

## Ciclo rápido de desenvolvimento
- **Enquanto escreve e testa: `python tools/dev.py`** (~15 s) compila só os arquivos alterados desde a última compilação completa; em
  scripts de teste, `dev.command("-Xmx2G")` liga o servidor com eles. A compilação completa (~2 min: 50 s de javac, 50 s do conversor
  FastUtil, 14 s do bundler) fica para o fim, uma vez só, antes do commit.
- Iteração local: `./gradlew createBundlerJar` (~6 s sem mudanças) em vez de `createPaperclipJar` (~130 s, gera diff binário contra o jar da Mojang). Paperclip só para release.
- Depois de editar `paper-server/src/minecraft/java`: `./gradlew fixupSourcePatches` e `./gradlew rebuildPatches`.
- A/B: `python benchmark/ab.py before.jar after.jar --quick [--histogram]` roda os dois jars em paralelo (~2,5 min). Métricas de memória são confiáveis em paralelo; MSPT só para diferenças grandes — confirme mudanças de CPU com runs sequenciais.

## Templates (ver TEMPLATES.md)
- Novo interruptor = um campo com `@Setting("categoria.nome")` em `WorldSettings` (por mundo) ou `GlobalSettings` (servidor) + um gancho `// DreamServer - template ...` no código do jogo.
- Toda opção nova precisa de um texto em `paper-server/src/main/resources/dream-settings.txt` (vai para o `dream.yml` e os templates); um teste falha sem ele.
- O valor padrão do campo é SEMPRE o comportamento vanilla/Paper (o template `vanilla` não muda nada). Valores "não mexer" usam `-1` ou `"default"`.
- Ganchos em código que só existe nos patches de feature do Paper (ex.: Moonrise) causam conflito no `fixupSourcePatches`: prefira pontos de entrada vanilla (`BlockStateBase.tick`, `FluidState.tick`, etc.).
- Rode `fixupSourcePatches` e `rebuildPatches` em chamadas separadas e nunca com a saída cortada (pipe para `head`/`tail`): interromper o `rebuildPatches` apaga os patches.
