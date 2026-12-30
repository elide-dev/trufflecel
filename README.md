<p align="center">
  <img src="docs/images/trufflecel-banner.png" width="100%" alt="TruffleCEL, CEL on Truffle: a split stone gateway opens onto a lit path between lotus ponds at blue hour">
</p>

<h1 align="center">TruffleCEL</h1>

<p align="center">
  <strong>CEL on GraalVM Truffle.</strong><br>
  An independent <a href="https://cel.dev/">Common Expression Language</a> parser, type checker and evaluator for Java and Elide.
</p>

<p align="center">
  <a href="https://github.com/elide-dev/trufflecel/actions/workflows/ci.yml"><img src="https://github.com/elide-dev/trufflecel/actions/workflows/ci.yml/badge.svg" alt="CI"></a>
  <a href="https://codecov.io/gh/elide-dev/trufflecel"><img src="https://codecov.io/gh/elide-dev/trufflecel/graph/badge.svg?token=LH1rsnWmBY" alt="Codecov"></a>
  <a href="https://codspeed.io/elide-dev/trufflecel"><img src="https://img.shields.io/endpoint?url=https://codspeed.io/badge.json%3Frepository%3Delide-dev/trufflecel" alt="CodSpeed"></a>
  <a href="https://github.com/elide-dev/trufflecel/releases"><img src="https://img.shields.io/github/v/release/elide-dev/trufflecel?include_prereleases" alt="Release"></a>
  <a href="https://scorecard.dev/viewer/?uri=github.com/elide-dev/trufflecel"><img src="https://api.scorecard.dev/projects/github.com/elide-dev/trufflecel/badge" alt="OpenSSF Scorecard"></a>
  <a href="https://www.bestpractices.dev/en/projects/16472"><img src="https://www.bestpractices.dev/projects/16472/badge" alt="OpenSSF Best Practices"></a>
  <a href="https://www.graalvm.org/"><img src="https://img.shields.io/badge/Java-25-blue" alt="Java 25"></a>
</p>

<p align="center">
  <a href="#get-started">Get started</a> ·
  <a href="#performance-and-memory">Benchmarks</a> ·
  <a href="#compatibility-and-safety">Compatibility</a> ·
  <a href="docs/README.md">Documentation</a> ·
  <a href="CONTRIBUTING.md">Contribute</a> ·
  <a href="https://github.com/elide-dev/trufflecel/releases">Releases</a>
</p>

Compile reusable policies, validation rules and filters for GraalVM JVM or Native
Image, with optional guest compilation for hot expressions. Production code has no
cel-java dependency.

## Get started

Use Java 25 and Elide GraalVM `25.7.0-elide.17`. TruffleCEL **0.20.0** uses
TruffleData **0.30.0**. Add the thin core JAR and the matching runtime repository.

```kotlin
repositories {
    mavenCentral()
    maven("https://maven.elide.dev")
    maven("https://maven.elide.dev/gvm-elide/25.7.0-elide.17")
}
dependencies {
    implementation("dev.elide:trufflecel-core:0.20.0")
}
```

```java
import dev.trufflecel.Cel;
import java.util.List;
import java.util.Map;

var policy = Cel.compile("user.age >= 18 && 'admin' in user.roles");
boolean allowed = policy.test(Map.of(
    "user", Map.of("age", 30, "roles", List.of("admin"))));
```

Compile once and reuse across threads. Each evaluation has its own activation,
scopes, and operation budget. Map inputs are borrowed, so keep their contents stable
until evaluation returns. Use `Activation.snapshot(bindings)` for reusable owned
inputs. Declare an environment with `Cel.newBuilder()` for typed variables,
custom functions, and explicit resource limits.

RE2/J is optional. For compatibility-mode regex support, add
`com.google.re2j:re2j:1.9`. Applications can omit it by selecting
[TruffleRegex-only mode](docs/INTEGRATION.md#omitting-re2j), subject to its explicit
context and supported-pattern contract.

### Choose an artifact

| Maven coordinate | Purpose |
| --- | --- |
| `dev.elide:trufflecel-core` | Compiler, evaluator, Polyglot language and native TruffleData rows |
| `dev.elide:trufflecel-protobuf` | Protobuf inputs, wire decoding and canonical CEL AST interchange |
| `dev.elide:trufflecel-json` | Oracle Truffle JSON input conversion |
| `dev.elide:trufflecel-processor` | Build-time generation of reflection-free POJO, JavaBean and record adapters |

Use matching versions. Put the processor on the annotation processor path. Generated
adapters depend on core. The direct Java API does not require a Polyglot context.
The registered language ID is `cel`. See [integration](docs/INTEGRATION.md) for
ownership, numeric and presence semantics, and [publishing](docs/PUBLISHING.md)
for Maven/Bazel consumption and runtime dependencies.

## Performance and memory

Start with **interpreter-to-interpreter** results under the same host runtime.
Guest JIT is a separate choice for hot, reused expressions. Warmed evaluation
excludes compilation and warmup. The [comparison guide](docs/BENCHMARK_COMPARISON.md)
explains the evidence, comparator settings, and remaining limits in response to
upstream methodology feedback.

The [0.17.0 report](docs/benchmarks/release-0.17.0-20261210/README.md) covers six
fixtures, including protobuf policy, materialized repeated fields, maps/regex,
wide activations, and optimizer opportunities. cel-java 0.15.0 runs with both
default and constant-folding/CSE planners. Every non-scalar fixture retains all
69 bindings. Figures use ordinary Map inputs and three forks per cell in one
guarded round on the recorded Linux host. They do not establish universal rankings.

| Metric | TruffleCEL interpreter, lower / tied / higher | Guest JIT, lower / tied / higher |
| --- | ---: | ---: |
| Hot evaluation time | 12 / 0 / 0 | 12 / 0 / 0 |
| Current-thread allocation per evaluation | 11 / 1 / 0 | 12 / 0 / 0 |
| Current whole-process RSS | 5 / 0 / 7 | 3 / 0 / 9 |
| Lifetime peak whole-process RSS | 8 / 0 / 4 | 3 / 0 / 9 |

Each mode is compared with the lower cel-java planner aggregate for that metric,
fixture and runtime. Counts are descriptive, not significance tests. Two of the
interpreter peak-RSS comparisons have overlapping fork ranges.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/benchmark-0.17.0/interpreter-time-dark.svg">
  <img alt="Interpreter evaluation time on JVM and Native Image: the TruffleCEL interpreter is lower than both cel-java planners in all 12 fixture and runtime comparisons, from 1.29 to 36.99 times faster." src="docs/images/benchmark-0.17.0/interpreter-time-light.svg">
</picture>

<details>
<summary>Hot evaluation with guest JIT</summary>

Guest compilation is forced before timing and its cost is excluded.

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/benchmark-0.17.0/evaluation-time-dark.svg">
  <img alt="Hot evaluation time with both TruffleCEL modes: interpreter and guest JIT are each lower than the best cel-java planner in 12 of 12 comparisons." src="docs/images/benchmark-0.17.0/evaluation-time-light.svg">
</picture>

</details>

<details>
<summary>Allocation per evaluation</summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/benchmark-0.17.0/evaluation-allocation-dark.svg">
  <img alt="Current-thread allocation per evaluation: interpreter lower in 11 of 12 comparisons and tied at 96 bytes for JVM scalar. Guest JIT lower in 12 of 12." src="docs/images/benchmark-0.17.0/evaluation-allocation-light.svg">
</picture>

</details>

<details>
<summary>Current and peak process memory, where TruffleCEL is higher in most comparisons</summary>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/benchmark-0.17.0/evaluation-rss-dark.svg">
  <img alt="Current process RSS: interpreter lower in 5 and higher in 7 of 12 comparisons. Guest JIT lower in 3 and higher in 9. Native Image protobuf, repeated protobuf, map and regex, and optimizer fixtures use more memory with TruffleCEL." src="docs/images/benchmark-0.17.0/evaluation-rss-light.svg">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/benchmark-0.17.0/evaluation-peak-rss-dark.svg">
  <img alt="Lifetime peak process RSS: interpreter lower in 8 and higher in 4 of 12 comparisons, with two overlapping fork ranges. Guest JIT lower in 3 and higher in 9." src="docs/images/benchmark-0.17.0/evaluation-peak-rss-light.svg">
</picture>

</details>

[All cards and controls](docs/images/benchmark-0.17.0/README.md) ·
[Every plotted value](docs/images/benchmark-0.17.0/cards.md) ·
[All values and ranges](docs/benchmarks/release-0.17.0-20261210/tables.md) ·
[0.11.0 report](docs/benchmarks/release-0.11.0-20261110/README.md)

**Input preparation changes the comparison.** cel-java copies ordinary maps but
reuses Guava ImmutableMaps. In the [separate prepared-input controls](docs/images/benchmark-0.17.0/README.md#prepared-input-controls),
JVM scalar-wide cel-java allocation falls from 2,936 to 72 B/op, below TruffleCEL
interpreter's 120 B/op. Caller preparation is excluded. Only two fixtures have
these controls, and ordinary-map counts do not apply to every input API.

**Memory and startup remain tradeoffs.** Allocation is current-thread bytes/op,
not retained heap. RSS covers the whole process, including setup and compilation.
The shared comparison binary is not a standalone deployment footprint.
[Startup/payback](docs/benchmarks/startup-payback-20261108/README.md) and
[retained-heap](docs/benchmarks/retained-20261108/README.md) measurements use earlier
TruffleData 0.9.0 artifacts, and are explicitly historical. Current-release
startup/payback and separate deployment-size measurements remain open evidence gaps.

CI also runs [CodSpeed simulation](https://codspeed.io/elide-dev/trufflecel),
allocation limits and native guest-compilation gates. CodSpeed instruction counts
are distinct from JVM/JIT throughput. See [methodology and historical reports](docs/BENCHMARKS.md).

## Compatibility and safety

All **2,771 cases in the pinned 32-file cel-conformance corpus** run without skips, through
both a test fixture and the shipped protobuf adapter, and through frontend and
canonical AST paths. An additional 449-case negative/edge table checks rejection
phase and defined error categories, and 382 cases also run against cel-java with both
parsers and optimizer settings, with documented divergences.

This is evidence for the tested contracts, not exhaustive CEL specification
compliance. CI enforces **99.8% line and branch coverage**, resource-limit and
concurrency tests, and coverage-guided frontend/decoder fuzzing. Read
[compatibility and limitations](docs/COMPATIBILITY.md), [validation](docs/VALIDATION.md),
and the [threat model](docs/THREAT_MODEL.md) before exposing expressions to untrusted input.

## Build and contribute

Bazelisk selects the pinned Bazel and GraalVM toolchains. Local development needs
no BuildBuddy credentials.

```sh
bazel run --config=local //bazel/gazelle:update
bazel run --config=local //tools:format
bazel test --config=local //...
bazel coverage --config=local //src/test/...
bazel run --config=local //tools:coverage
```

The default configuration uses BuildBuddy RBE, and `--config=local` uses the host.
Native guest-JIT qualification runs on Linux. See [Bazel setup](docs/BAZEL.md),
[contributor guidance](CONTRIBUTING.md), [agent guidance](AGENTS.md), and
[CI](docs/CI.md). Contributions of code, tests, documentation, and reproducible
performance investigations are welcome.

## Community, security and licensing

[Support](SUPPORT.md) · [Governance](GOVERNANCE.md) ·
[Code of conduct](CODE_OF_CONDUCT.md) · [Security policy](SECURITY.md) ·
[OpenSSF evidence and remaining work](docs/OPENSSF.md)

First-party TruffleCEL is dual-licensed under [Apache-2.0](LICENSE-APACHE) or
[MIT](LICENSE-MIT), at your option (`Apache-2.0 OR MIT`). Contributors offer their
work under both alternatives and retain copyright under the
[contributor agreement](CONTRIBUTOR_AGREEMENT.md). [Third-party components](THIRD_PARTY.md)
retain their own terms and notices. Report vulnerabilities privately using the
[security process](SECURITY.md).
