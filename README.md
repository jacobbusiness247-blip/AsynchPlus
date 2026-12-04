# AsyncPlus

AsyncPlus is a Java 21 library that implements the concurrency operators proposed in the
dissertation *Advanced concurrency operators: Async++* (Y. Livshits, MSc Software
Engineering, University of Oxford, 2007). Every unit of work is an **expression**
(`Expr<T>`): something that produces exactly one value and then completes, the
dissertation's `BaseExpression`. Operators take expressions and return expressions, so a
program is an evaluation tree and the library owns threads, joins, timeouts and
cancellation.

```java
// Chapter 3 of the dissertation: A + B, or 0 if it takes longer than 10 seconds.
Expr<Integer> logic = Async.call(A::doWorkA).plus(Async.call(B::doWorkB)); // |+|
int result = logic.race(Async.timer(Duration.ofSeconds(10), 0)).run();     // |~|
```

Switching A and B from sequential to parallel is a one-line change: replace
`seq(a, b).map(p -> p.first() + p.second())` with `a.plus(b)`.

## Operators

| Dissertation expression | AsyncPlus | Execution |
| --- | --- | --- |
| BaseExpression / LiteralExpr | `of(v)`, `call(() -> ...)`, `compute(() -> ...)` | one leaf (virtual thread, or CPU pool for `compute`) |
| SeqPairExpr | `seq(a, b)` → `Pair<A,B>` | a, then b |
| ParPairExpr | `par(a, b)` → `Pair<A,B>` | in parallel |
| ConPairExpr, operator `\|~\|` | `race(a, b)`, `a.race(b)` | first value wins, loser cancelled |
| SeqListExpr | `seqList(s1, ..., last)` | in order, value of last |
| IfExpr | `ifThen(cond, thenE, elseE)` | cond, then one branch |
| EqualExpr | `eq(a, b)` | operands in parallel |
| GetFirstExpr / GetSecondExpr | `first(p)`, `second(p)` | |
| PlusExpr, operator `\|+\|` | `plus(a, b)`, `a.plus(b)` | operands in parallel |
| LetExpr / LetPairExpr | `let(var, e)` | stores the value in a scoped `Var<T>` |
| ReadMemoryExpr / ReadPairMemoryExpr | `read(var)` | |
| *Future work in the dissertation* | | |
| Minus, Multiply, Divide, Modulus, Negation | `minus`, `times`, `div`, `mod`, `negate`, `sum` | operands in parallel |
| Compare, And, Or | `compare`, `lt`, `gt`, `ne`, `not`, `and`, `or` | `and`/`or` short-circuit concurrently |
| Parallel List, Concurrent List | `parList(...)`, `raceList(...)`, `hedge(delay, ...)` | all / first |
| For Each, While, Switch, Try Catch | `forEach(items[, limit], f)`, `whileDo`, `match`, `tryCatch` | |
| Scope of variables | `scope(e)` | nested variable scope |
| Exceptions | `tryCatch`, `recover`, `orElse`, `retry`, `timeout` | |

Other helpers: `timer`, `sleep`, `defer` (build large or recursive trees lazily),
`combine` (2 to 6 operands in parallel), `Expr.shared()` (evaluate a sub-expression once
per run even if several branches use it), and `limit(Limiter, e)` (cap concurrency
without blocking threads).

### Semantics

- Expressions are lazy and reusable; nothing runs until `run()` or `runAsync()`.
- Leaves run on virtual threads by default, so blocking I/O inside a leaf is cheap.
- `race` returns the first successful value and cancels (interrupts) the other branch; it
  fails only if every branch fails. `par`, `plus` and the other parallel operators fail
  fast and cancel their siblings.
- When `run()` returns, everything the evaluation started has been cancelled.
- Each run has its own variables; `scope` nests them. This replaces the dissertation's
  single global Memory process.

## Repository layout

| Path | Contents |
| --- | --- |
| `asyncplus-core` | the library and its tests |
| `projects` | the five test projects, each in sequential Java, concurrent Java and AsyncPlus, plus correctness tests |
| `benchmarks` | JMH benchmarks and extra metrics |
| `scripts/code_metrics.py` | lines of code and concurrency primitives per implementation |
| `results/` | raw benchmark output and the report |

## Build and run

Requires JDK 21 and Maven 3.9.

```bash
mvn install                                         # build and run all tests
java -jar benchmarks/target/benchmarks.jar -rf json -rff results/jmh.json
java -cp benchmarks/target/benchmarks.jar io.asyncplus.bench.ExtraMetrics > results/extra_metrics.csv
python3 scripts/code_metrics.py > results/code_metrics.csv
```

See [`results/REPORT.md`](results/REPORT.md) for the results.
