# Working on TruffleCEL

TruffleCEL is an independent CEL parser, type checker, and Truffle evaluator.
Production code must not depend on cel-java; it is a benchmark comparison only.
Read CONTRIBUTING.md, SECURITY.md, and the relevant docs before changing behavior.

## Layout and build

- `src/main/java/dev/trufflecel`: frontend, runtime, instrumentation and adapters.
- `src/test/java/dev/trufflecel`: unit, integration and upstream conformance tests.
- `third_party/cel-spec`: pinned upstream corpus; preserve its license and provenance.
- `benchmarks`: CodSpeed, upstream comparison, allocation and native guest-JIT gates.
- `bazel/gazelle`: target generation; update generated targets with Gazelle.
- `tools/release`: Maven packaging, validation and immutable publication.

Use Bazel, with `.bazelversion` and the GraalVM toolchains in MODULE.bazel.
Never read, print, commit or copy credentials from `user.bazelrc` or local credentials.
Do not replace pinned GraalVM with the system JDK.

Builds default to BuildBuddy RBE (`common --config=remote` in `.bazelrc`). Do not add
`--config=local` by habit: local execution runs every compile, test, coverage and
native-image action on the host. Before choosing a profile, find out whether a
BuildBuddy credential is configured anywhere Bazel reads rc files, without printing it:

```sh
grep -ls 'x-buildbuddy-api-key' user.bazelrc .bazelrc.user ~/.bazelrc /etc/bazel.bazelrc 2>/dev/null
[ -n "${BUILDBUDDY_API_KEY:-}${BUILDBUDDY_APIKEY:-}" ] && echo 'BuildBuddy key in environment'
[ -n "${BAZELISK_BAZELRC:-}" ] && echo "extra rc: $BAZELISK_BAZELRC"
grep -hs '^\s*\(try-\)\?import' user.bazelrc ~/.bazelrc /etc/bazel.bazelrc 2>/dev/null
```

Follow any `import`/`try-import` the last command lists (and any `--bazelrc` in
`.bazeliskrc` or your wrapper) and grep those files the same way. A match anywhere
means RBE is available: build, test and coverage remotely. Use `--config=local` only
when no credential exists (forks, uncredentialed machines), for `bazel run` workspace
tools on macOS (RBE produces Linux executables), and for `//tools:coverage`, which
reads the local coverage report. Run at most one local Bazel build at a time on a host;
never run local builds from several worktrees in parallel.

```sh
bazel run //bazel/gazelle:update
bazel run //tools:format
bazel test //...
bazel coverage //src/test/...
bazel run --config=local //tools:coverage
```

Static analysis is Error Prone, NullAway and the trufflecheck Truffle rules
(`tools/trufflecheck`). `--config=trufflecheck` enforces the profile. Production
code (`src/main`) has no findings and CI enforces it there
(`bazel build --config=trufflecheck //src/main/...`); tests, benchmarks and tools
still have open findings in `docs/TRUFFLECHECK_BASELINE.md`, so they are reported only.
Fix findings or add a narrow, commented `@SuppressWarnings`, then regenerate the
baseline with `bazel run //tools/trufflecheck:report` (add `-- --local` only without
credentials). The
`elide-dev:truffle-language` skill (plugin enabled in `.claude/settings.json`)
covers the rules' principles; use it when changing nodes, DSL, interop or frames.

CI additionally runs `bazel test //benchmarks:jit_smoke` on Linux. Changes affecting
compilation, allocation or native behavior need that gate; JVM success alone does
not establish Native Image compatibility. For workflow changes run `actionlint` and
`python3 -m unittest discover -s .github/scripts -p 'test_*.py'`.

## Change requirements

Preserve CEL error semantics, bounded execution, concurrent program reuse, and
Truffle instrumentation tags. Avoid reflection, runtime resource loading and host
object retention on native paths. Add meaningful regression tests for behavior
changes; do not exclude production code to satisfy the 99.8% coverage floors.
Use the complete conformance corpus without silently skipping failures.

Keep Maven pins, lockfiles and publication POMs consistent. Follow
`docs/MAINTENANCE.md` for dependency updates and known automation limits.
Never rewrite published releases or historical benchmark measurements.
Keep changes focused, inspect the diff, and report actual validation and limitations.
Use conventional commits and style the names TruffleCEL and TruffleData.

## Evidence and benchmark communication

Read docs/BENCHMARK_COMPARISON.md before changing benchmark claims or charts.
Lead with interpreter-to-interpreter results on the same runtime. Separate guest
JIT and its compilation/warmup cost, ordinary versus prepared inputs, and
allocation versus current/peak RSS and retained heap. Preserve all fixtures,
optimizer/parser settings, full activations, materialized outputs, raw forks and
source identities. Do not pool different hosts, protocols or dependency versions.
Conformance corpus success is not exhaustive specification compliance.

Generate charts from retained data with tools/bench/charts/render_cards.py and its
pinned requirements; archived charts are reproduced at the commit that drew them.
Verify values, comparison counts, exact fonts, SVG/PNG appearance and checksums. Keep text alternatives and unresolved evidence gaps.
Never hand-edit plotted numbers, select only favorable cells or relabel historical
startup/retained-heap results as current-release measurements.

## Collaboration, trust and attribution

Preserve unrelated working-tree changes and run builds sequentially in a checkout.
Explain what changed, what was actually validated and what remains uncertain.
Do not manufacture human review, DCO certification, cryptographic signatures,
security properties or release provenance. The submitter remains accountable for
AI-assisted work under CONTRIBUTOR_AGREEMENT.md. Follow CODE_OF_CONDUCT.md in
reviews and public technical discussions; critique evidence and implementations.

Use read-only workflow defaults, full-SHA action pins and disabled checkout
credentials. Scope writes to the jobs that need them; do not execute fork code in
a privileged context. Preserve release gates and immutable version tags. Keep
repository-rule changes reviewable and record any explicitly authorized bypass.
Do not weaken safeguards or hide findings to improve Scorecard.

First-party licensing is Apache-2.0 OR MIT. Preserve third-party notices and
font/data/schema provenance; see THIRD_PARTY.md. Do not claim a badge, independent
rebuild or organization security setting without evidence. Keep outstanding
OpenSSF work in docs/OPENSSF.md and detailed adoption material in docs/.
