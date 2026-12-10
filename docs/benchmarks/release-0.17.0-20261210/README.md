# TruffleCEL 0.17.0 guarded measurements on unclemax

This is a fresh cross-engine comparison of the published TruffleCEL 0.17.0 source,
TruffleData 0.23.0, Elide GraalVM 25.6.0-elide.11 and cel-java 0.15.0. It is not a
controlled before/after experiment attributing changes to one dependency or release.
The [0.11.0 report](../release-0.11.0-20261110/README.md) and its charts remain
unchanged; the two rounds are not pooled.

## Results

This guarded round ran from 22:03:36 to 22:40:26 UTC and completed every phase.
The guard made 440 measurement-stage observations at five-second intervals; none
recorded competing compute work, and the highest one-minute load was 2.16.
No timing cell has a fork with more than 10% first-two/last-two window drift.
[host-audit.json](host-audit.json) retains per-phase load ranges and the guard
summary. These observations do not prove the absence of all interference.

[Complete tables](tables.md) and [all fork values](summary.json) retain every cell.
The following counts compare each TruffleCEL mode against the lower cel-java
planner aggregate separately for each fixture, runtime and metric.

| Metric | Interpreter lower / tied / higher | Guest JIT lower / tied / higher |
| --- | ---: | ---: |
| Hot evaluation time | 12 / 0 / 0 | 12 / 0 / 0 |
| Current-thread allocation per evaluation | 11 / 1 / 0 | 12 / 0 / 0 |
| Current whole-process RSS | 5 / 0 / 7 | 3 / 0 / 9 |
| Lifetime peak whole-process RSS | 8 / 0 / 4 | 3 / 0 / 9 |

Observed overlapping fork ranges (out of 12 per mode): allocation, interpreter 1
(the JVM scalar tie at 96 B/op); peak RSS, interpreter 2 (Native Image repeated
protobuf and optimizer policy, both within 0.5% of cel-java). No time or current-RSS
comparison has overlapping ranges.

The interpreter evaluates 1.29 to 36.99 times faster than the lower cel-java
planner across the 12 comparisons. Process memory remains the tradeoff: on Native
Image the guest JIT mode holds 92% to 184% more current RSS than cel-java for the
protobuf, repeated-protobuf, map/regex and optimizer fixtures.

JVM scalar-wide cel-java allocation falls from 2,936 to 72 B/op with prepared
immutable inputs, versus TruffleCEL interpreter's 120 B/op in the main suite;
time falls from 537–542 to 25–26 ns/op. Caller preparation is excluded; both
planners and both runtimes are retained in the separate control tables.

[Prepared-input controls](prepared-inputs.md) · [Ingestion allocation](ingestion.md) ·
[Benchmark cards](../../images/benchmark-0.17.0/README.md)

## Source and host

The measured source is release tag `v0.17.0`, commit
`23ba3a07ab96fd3e9f33e33cb8743a9b16a4e307`. [source.json](source.json) records all
166 tracked production, dependency, build and harness input hashes, the exact
Bazel command, and the GraalVM archive checksum. The allowlist rule is unchanged
from 0.11.0; the eight additional files were added to the tree since then.
Harness changes since 0.11.0 are formatting, Error Prone annotations, one
dependency edge and the Native Image build-time initialization of Gson's
`GenericArrayTypeImpl` required by Elide GraalVM 25.6.0-elide.11; fixtures,
inputs, iteration counts and measurement code are unchanged.
[build.json](build.json) records the successful BuildBuddy invocation and the six
artifact hashes and sizes. Artifacts were built on Linux RBE and copied to
unclemax; all six transfer hashes and the downloaded runtime archive checksum were
verified before execution, and `runtime-check.py` confirmed after the round that
the measured `bin/java`, release metadata, modules and `libjvm` match the pinned
archive (`runtime-verification.json` in the raw archive).

The Elide GraalVM 25.6.0-elide.11 archive identifies itself in the Java banner as
`GraalVM CE 25.6.0-dev+0.1` (JDK 25.0.5.1, JVMCI 25.6-b27); the archive hash, not
the banner string, identifies the runtime.

Unclemax is a Linux x86-64 AMD Ryzen Threadripper PRO 9965WX host with 48 logical
CPUs, kernel 7.0.0-43-generic. Measurements run serially with affinity restricted
to CPUs 2–9. The host is shared: another user's benchmark campaign kept it busy
for about two hours after launch, during which the guard waited and measured
nothing. This round then waited for 180 seconds without detected competing compute
processes, and
sampled process and load information every five seconds. The guard aborts only
our entire round if competing work appears. Its script and observations are
retained in the raw archive. No CPU isolation, exclusive machine reservation, governor changes,
NUMA tuning, or THP changes are claimed. The existing shared TruffleCEL measurement
lock prevents overlapping runs that honor that lock.

Each phase records CPU/kernel/governor information, observed load, exact commands,
Java banner and flags, runtime-file hashes, source identity, and artifact hashes.
The validator requires the same host, kernel, CPU affinity, runtime and artifacts
across the six evaluation/control phases. A low observed load does not prove
absence of all interference.

## Protocol

The ordinary-map matrix covers six fixtures: scalar, wide activation, protobuf
policy, materialized repeated protobuf lists, maps/regex, and optimizer policy.
Every fixture checks four input variants. Scalar uses one binding; the other five
retain all 69 bindings. The repeated-list result contains all 77–80 output elements
from 128 inputs. Input construction and protobuf ingestion are outside hot timing.

TruffleCEL interpreter and guest JIT run against both cel-java default and
constant-folding/CSE planners. Interpreter comparisons lead the presentation.
Guest compilation is forced before timing and its cost is excluded. Every relevant
fork validates the actual regex backend, compilation mode and last-tier state;
compiler failures and compiler performance warnings fail qualification.

JVM timing uses JMH 1.37, three forks, five one-second warmups and five one-second
measurements per cell. The aggregate is the mean of three fork means. JVM host
compilation uses C2 (`-XX:-UseJVMCICompiler`); Truffle guest compilation remains
available for the explicitly separate guest-JIT mode. Native timing uses three
fresh processes, five warmup and seven measurement windows; the aggregate is the
median of three process medians. Timing has no allocation profiler attached.
Both runtimes use 512 MiB initial/maximum heaps; native uses Serial GC.

Memory runs use separate fresh processes with five warmup and seven measured
batches of 65,536 evaluations. A calibrated per-thread allocation counter excludes
compiler/background threads. Current RSS comes from `smaps_rollup.Rss`; lifetime
peak RSS comes from `status.VmHWM`, with program and inputs still live. Guest JIT
performs 2,000 additional preparation calls and forced compilation. RSS includes
setup, compilation, calibration and sampled work at an uncontrolled GC position.
It is neither retained heap nor equal total work from process launch. The combined
comparison artifacts do not establish standalone deployment footprint.

The separate [prepared-input controls](prepared-inputs.md) compare ordinary maps
and caller-prepared Guava ImmutableMaps for scalar-wide and protobuf-policy,
with both cel-java planners and both runtimes. All 69 bindings remain present,
the captured-array lookup is matched, and caller-side preparation is excluded.
These controls do not contribute to the ordinary-map comparison counts.

The separate [ingestion allocation table](ingestion.md) covers ordinary protobuf
messages, a 64 KiB unknown payload and MessageSet normalization. Each cell has
three fresh processes and seven fixed-work windows per operation. Correctness and
allocation-counter calibration are required. These are allocation observations,
not ingestion throughput or retained-memory claims.

## Limits and reproduction

The complete round requests 288 primary evaluation processes, 96 prepared-input
control processes, and 18 ingestion processes. Three-fork ranges and point estimates
are descriptive, not significance tests. Time-based warmup is not convergence
proof. No alternate HotSpot distribution, fresh startup/payback measurement,
retained-heap study or separate production-image size comparison is included.
Historical reports retain their original dependency versions and evidence gaps.
The separate CI comparison uses another host and protocol and is not pooled here.

[raw.tar.gz](raw.tar.gz) retains all raw windows, logs, process-memory snapshots,
metadata, run scripts, driver copies, the guard script, its status and every
five-second host observation. [measured-source.tar.gz](measured-source.tar.gz)
preserves the allowlisted source inputs without credentials or unrelated files.
[SHA256SUMS](SHA256SUMS) covers the retained report. Large benchmark executables and
the GraalVM archive are omitted; their verified hashes and build command are retained.

```sh
report=docs/benchmarks/release-0.17.0-20261210
mkdir /tmp/trufflecel-017-raw /tmp/trufflecel-017-source
tar -xzf "$report/raw.tar.gz" -C /tmp/trufflecel-017-raw
tar -xzf "$report/measured-source.tar.gz" -C /tmp/trufflecel-017-source
python3 "$report/verify.py" /tmp/trufflecel-017-raw --source-root /tmp/trufflecel-017-source
python3 "$report/summarize_evaluation.py" --raw /tmp/trufflecel-017-raw/evaluation --output "$report"
python3 "$report/summarize_controls.py" /tmp/trufflecel-017-raw "$report"
python3 "$report/audit_host.py" /tmp/trufflecel-017-raw "$report"
# With tools/bench/charts/requirements.txt installed in an isolated environment:
python3 tools/bench/charts/render_cards.py --report "$report" \
  --output /tmp/trufflecel-017-cards --measured 2026-12-10
```
