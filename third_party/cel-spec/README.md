# Upstream CEL conformance data

- [cel-spec v0.27.0](https://github.com/cel-expr/cel-spec/tree/5d98b717892b04a55182003815cd43148c29b896) supplies the CEL and service schemas pinned in `REVISION`.
- [cel-conformance v0.1.0](https://github.com/cel-expr/cel-conformance/tree/ba9e74137108323a01b04d977f781f9ee147b61b) supplies the tests and fixture schemas pinned in `CONFORMANCE_REVISION`.

License: Apache-2.0, retained in `LICENSE`.

`corpus.json` is a lossless protobuf-JSON import of upstream `tests/simple/testdata/*.textproto`
using protobuf's official text parser, with original field names and numeric enum values.
`schemas.json` contains descriptor-derived data for test fixture objects and extensions.
Neither file is on the runtime classpath. Regenerate from both pinned checkouts with:

```sh
python tools/import_conformance.py /path/to/cel-spec /path/to/cel-conformance
```

Regeneration requires `protoc` and Python `protobuf`; ordinary Bazel builds/tests do not.
The importer checks the source revision and fails on unknown textproto fields/types.
`ConformanceTest` executes all 2,771 cases in all 32 imported files, with no suite
allowlist, per-case skips, or expected-failure mechanism. `unknowns` is an empty upstream
file; it contributes no cases. This includes bindings, block, encoders, sets, proto2
extensions, and plumbing in addition to the previously enabled core and extension suites.
The plumbing cases execute through the JVM harness. A separate gRPC service is available at
`//tools/conformance:server`; see `docs/INTERCHANGE.md`. Each corpus case also executes
through canonical protobuf AST export/import, without replacing the direct frontend check.
Each path also runs with the shipped `ProtobufType` adapter. The proto2/proto3 files under
`proto/cel/expr/conformance/` are unmodified copies from cel-conformance, including their
copyright notices. Bazel generates test-only Java fixtures using the pinned protoc; these
classes never enter production artifacts. Expected protobuf messages are constructed with
protobuf-java, independently of the adapter being checked. The production fixture explicitly
allows 512 fields/types (the upstream all-types schema exceeds the default 256-field limit).
The four paths execute 11,084 tests; there remain 2,771 distinct upstream cases.

`proto/` contains unmodified syntax, checked-AST, value, evaluation and conformance-service
schemas from the pinned cel-spec revision. Bazel compiles their descriptors and embeds
them in the optional protobuf artifact. Runtime code does not load schema resources.

An upstream case encoded as `eval_error` may be rejected earlier by the checker; in that
situation the harness also parses and executes unchecked to verify the required runtime
error. Syntax failures are never accepted this way. The harness checks that an evaluation
error occurs, not that its diagnostic text matches the upstream reference text.
