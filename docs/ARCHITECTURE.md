# TruffleCEL architecture

Compile expressions once, then evaluate them against fresh inputs. The frontend implements
CEL parsing, name resolution, and gradual typing; each `Program` owns a reusable Truffle call
target. Evaluation state belongs to the individual call.

```mermaid
flowchart LR
    Source["CEL source"] --> Parser["Parser"]
    Parser --> Checker["Type checker"]
    Env["Declarations and bindings"] --> Checker
    Checker --> Program["Program / Truffle AST"]
    Input["Input variables"] --> Activation["Activation, scopes and budget"]
    Program --> Eval["Evaluate call target"]
    Activation --> Eval
    Eval --> Result["CEL value or error"]
    Program -. "Graal partial evaluation" .-> Code["Compiled guest code"]
    Code -.-> Eval
```

Truffle specializes expression execution and can compile hot guest code on a compatible
GraalVM runtime. Generic collections, libraries, input conversion, and object adapters use
explicit Truffle boundaries. The JVM and Native Image compilation gates exercise this split
and enforce allocation, AST-size, and compiler-graph budgets.

```mermaid
flowchart TB
    Host["Java / Elide embedder"] --> API["Cel / Environment / Program"]
    Host --> Polyglot["Polyglot Context: cel"]
    Polyglot --> Core["trufflecel-core"]
    API --> Core
    Rows["TruffleData batch / JDBC rows"] --> Data["DataType schema adapter"]
    Data --> Core
    Proto["Protobuf messages and wire data"] --> PB["trufflecel-protobuf / ProtobufType"]
    PB --> Core
    JSON["Oracle JSONObject / JSONArray"] --> JS["trufflecel-json / JsonValues"]
    JS --> Core
    Core --> Runtime["Embedder-supplied Truffle runtime"]
    Runtime --> JVM["GraalVM JVM"]
    Runtime --> Native["Native Image"]
```

The direct Java API does not require a Polyglot context. Optional adapters keep protobuf and
Oracle JSON dependencies out of the core JAR. Native TruffleData rows retain their schema;
host collections and JSON trees are converted to bounded CEL snapshots. See the
[integration guide](INTEGRATION.md) for object bindings, presence, and numeric semantics.

## Truffle API assessment

The [Truffle 25.7.0-elide.17 source](https://github.com/elide-dev/graal/tree/b4ee476548b8d06924d8df1b076aad7cf531bdbd/truffle)
and the matching API JAR in the Maven lock expose the following options. This updates
[the adoption survey](https://github.com/elide-dev/trufflecel/issues/141).
The order reflects the scope of a useful experiment. No speedup has been measured.

| Candidate | Applicability and decision |
| --- | --- |
| [RootNode.call](https://github.com/elide-dev/graal/blob/b4ee476548b8d06924d8df1b076aad7cf531bdbd/truffle/src/com.oracle.truffle.api/src/com/oracle/truffle/api/nodes/RootNode.java#L882-L909) | Available since 25.6. Test first on the JVM and Native Image. The Java entry is shared by every expression. Keep the concrete root visible to the host compiler and compare with the current explicit-location call on the same build. |
| [HostCompilerDirectives](https://github.com/elide-dev/graal/blob/b4ee476548b8d06924d8df1b076aad7cf531bdbd/truffle/src/com.oracle.truffle.api/src/com/oracle/truffle/api/HostCompilerDirectives.java#L180-L225) | Inspect Graal host inlining decisions before trying InliningRoot on handwritten execute methods. Test cold-path cutoffs separately. Keep C2, JVMCI host compilation, native interpreter and guest compilation results separate in [#142](https://github.com/elide-dev/trufflecel/issues/142). |
| Frame storage | ExprNode allocates auxiliary slots while lowering. WriteNode clears them and ExprNode copies them for frame snapshots. Changing to indexed slots requires planning the layout before constructing the frame descriptor and testing scope visibility during instrumentation. Defer until profiling identifies a cost. |
| [Bytecode DSL](https://github.com/elide-dev/graal/tree/b4ee476548b8d06924d8df1b076aad7cf531bdbd/truffle/src/com.oracle.truffle.api.bytecode/src/com/oracle/truffle/api/bytecode) | GenerateBytecode, BytecodeRootNode and TagTreeNode are present. A second backend would need lowering, source and tag mapping, and differential tests of evaluation order and budgets. Profile dispatch and retained program size first under [#140](https://github.com/elide-dev/trufflecel/issues/140). Threaded dispatch and mergeExplodeKey have no dispatch loop to optimize in this AST. |

For [#143](https://github.com/elide-dev/trufflecel/issues/143), both the 0.19.0 and
current API JARs contain the root overload. Program already initializes each root via
`getCallTarget()`. The equivalent entry is `root.call(null, -1, arguments)` when no
location or bytecode index is available. Preserve lazy creation and sharing of the
controlled and trace targets. ExpressionRoot inherits the default
[`isCloningAllowed() == false`](https://github.com/elide-dev/graal/blob/b4ee476548b8d06924d8df1b076aad7cf531bdbd/truffle/src/com.oracle.truffle.api/src/com/oracle/truffle/api/nodes/RootNode.java#L343-L355).
The evaluator has no direct guest call nodes, so automatic call-site splitting and
unboxed guest-to-guest calls have no current use here.
