# FastUtil converter

Troca coleções `java.util` por FastUtil nas classes compiladas do servidor, durante a tarefa `:paper-server:jar`.
Nenhum arquivo-fonte do Paper muda: os merges do upstream continuam simples e o código novo do Paper é convertido sozinho.

- **Ligado por padrão** por decisão do dono, mesmo sem ganho medido (abaixo). Desligar: `./gradlew createBundlerJar -Pdream.fastutil=false`
- Lista de cada troca e de cada recusa, com o motivo: `paper-server/build/reports/fastutil-converter.txt`

| java.util | FastUtil | Quando troca |
|---|---|---|
| `ArrayList` | `ObjectArrayList` | o valor nunca é usado como `ArrayList` nem passa por um tipo genérico |
| `HashMap`, `HashSet` | `Object2ObjectOpenHashMap`, `ObjectOpenHashSet` | o mapa não sai da classe/pacote e a ordem de iteração não pode ser observada |
| `IdentityHashMap` | `Reference2ObjectOpenHashMap` | o mapa não sai da classe/pacote e `entrySet()` não é usado |

## O que fica em java.util, e por quê
- **Mapas e sets que são iterados ou entregues a outro código**: a ordem de iteração do FastUtil é outra.
  Exceção: chaves com hash de identidade (enums, `Class`...), cuja ordem já muda a cada execução.
- **`entrySet()`**: no FastUtil a entry aponta para uma posição da tabela e muda quando o mapa muda.
- **`LinkedHashMap`/`LinkedHashSet`**: o FastUtil aloca os arrays já no construtor e há ~10 mil mapas vazios
  no servidor; a troca aumentou a memória viva em ~9 MB. (tipo `linked` do conversor, desligado)
- **`EnumMap`, `ArrayDeque`, `TreeMap`, `Concurrent*`, `CopyOnWrite*`, `WeakHashMap`**: sem equivalente compatível.
- **paper-api**: não é convertida; é a parte que os plugins enxergam.

## Diferenças conhecidas
- `ObjectArrayList` não lança `ConcurrentModificationException`: quem altera a lista durante o `for` deixa de
  receber o erro e pode pular elementos.
- `putIfAbsent` em um mapa com valor `null` não substitui o `null`.
- Índice negativo lança `ArrayIndexOutOfBoundsException` (subclasse de `IndexOutOfBoundsException`).

## Resultado medido (2026-12-18, 2000 mobs, 60 s, ordem A-B-B-A)
| | original | convertido |
|---|---|---|
| MSPT médio | 25,3 / 24,0 | 22,6 / 24,4 |
| Alocação (MB/s) | 41,6 / 45,4 | 41,8 / 44,7 |
| Pausa total de GC (ms) | 767 / 800 | 720 / 732 |
| Memória viva (MB) | 304,9 / 305,4 | 303,9 / 307,4 |

Alocação e memória: empate. MSPT: dentro do ruído (o mesmo jar original variou de 20,9 a 37,4 ms no dia).
Os 10.492 testes do servidor passam nas classes convertidas.
