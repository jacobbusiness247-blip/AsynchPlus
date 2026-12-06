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

## Fine-grained parallelism: `Par` and `@Parallel`

For CPU work, AsyncPlus can make every independent call a parallel opportunity, down to the
smallest functions. Unused opportunities cost a few nanoseconds; the runtime turns the
oldest one into a real task only when a core is hungry (lazy task creation), so a program
that exposes millions of opportunities creates only a few dozen tasks.

Write plain sequential Java and mark it `@Parallel`:

```java
@Parallel
public static long eval(Node n) {
    if (n.op == 0) return n.value;
    long l = eval(n.left);
    long r = eval(n.right);
    return apply(n.op, l, r);
}
```

The `asyncplus-processor` annotation processor (add it to `annotationProcessorPaths`) runs
inside `javac` and generates `<Class>Par` with the same methods running in parallel. Call
`Par.run(() -> MyClassPar.eval(tree))`. It recognises `f(x) OP g(y)`, calls with two
`@Parallel` arguments, consecutive call statements, independent local declarations,
summing and for-each loops (`for (...) acc += f(i)`, `for (T x : list) process(x)`) and
state-walking `while` loops. Annotated code must not write shared state.

The same runtime can be called by hand: `Par.bothLong(Main::fib, n - 1, n - 2, Long::sum)`,
`Par.sumLong(0, n, i -> ...)`, `Par.both(...)`, `Par.reduce(...)`. Settings:
`-Dasyncplus.deep=8` (opportunities a worker keeps before running deeper calls
sequentially), `-Dasyncplus.pin=true` (pin workers to their NUMA node's CPUs),
`-Dasyncplus.groups=N` (simulate N sockets). See
[`results/OVERNIGHT_REPORT.md`](results/OVERNIGHT_REPORT.md) for measurements.

## Repository layout

| Path | Contents |
| --- | --- |
| `asyncplus-core` | the library and its tests |
| `projects` | the five test projects, each in sequential Java, concurrent Java and AsyncPlus, plus correctness tests |
| `asyncplus-processor` | the `@Parallel` compiler step |
| `benchmarks` | JMH benchmarks and extra metrics |
| `fairbench` | fair benchmarks against typical and expert Java, including the fine-grained problems |
| `showcase` | gzip, Jackson, a spreadsheet engine and Lucene, each typical vs expert vs AsyncPlus |
| `mathbench` | sparse matrix multiply (vs EJML) and huge-integer multiply, n! and pi (vs `BigInteger.parallelMultiply`); run with `scripts/run_math.sh`, results in `results/math/` |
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
