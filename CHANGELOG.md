# Changelog

## [0.17.0](https://github.com/elide-dev/trufflecel/compare/v0.18.0...v0.17.0) (2026-12-17)


### ⚠ BREAKING CHANGES

* support TruffleRegex-only execution with optional RE2/J ([#64](https://github.com/elide-dev/trufflecel/issues/64))
* Maven compatibility-mode regex consumers must declare com.google.re2j:re2j:1.8 explicitly. TruffleRegex-only consumers can omit it.
* CelException no longer extends IllegalArgumentException; callers that caught IllegalArgumentException to observe CEL failures must catch CelException (or RuntimeException).
* prepare protobuf evaluation and borrow stable inputs ([#16](https://github.com/elide-dev/trufflecel/issues/16))
* Map inputs must remain stable until evaluation returns. Normalize bindings on read and keep conversion slots evaluation-local. Use Activation.snapshot for eager validation and isolation; unused map bindings are no longer traversed.

### Features

* add binding validation, integrate CEL fixes and upgrade GraalVM and TruffleData ([#333](https://github.com/elide-dev/trufflecel/issues/333)) ([7acd48e](https://github.com/elide-dev/trufflecel/commit/7acd48e056f9548cbc8afa304d1c607ef842eb00))
* add opt-in lazy common-subexpression elimination ([c4e1613](https://github.com/elide-dev/trufflecel/commit/c4e1613a77ae44c5c059cce4b3feb35ded6df84b))
* add reusable activation snapshots with independent evaluation state ([48818b6](https://github.com/elide-dev/trufflecel/commit/48818b662612f08d21996eff96e3c82ca9343d89))
* add source-level tracing and asynchronous evaluation ([9e22886](https://github.com/elide-dev/trufflecel/commit/9e228861de48aca931ce4e85becd31272b995506))
* adopt TruffleData 0.1.0 native protobuf rows and codec ([c1c3ae9](https://github.com/elide-dev/trufflecel/commit/c1c3ae92e95b738bbb774b2950f9a7af8919a42e))
* adopt TruffleData 0.3.0 and GraalVM .24 ([b450e56](https://github.com/elide-dev/trufflecel/commit/b450e56bd4c96763f345e3b0c321ffb5755da9b8))
* API reference with elide-dev/doclet, -javadoc.jar and GitHub Pages ([#216](https://github.com/elide-dev/trufflecel/issues/216)) ([5b14df4](https://github.com/elide-dev/trufflecel/commit/5b14df498a5784424f26254976a26dda199ac1cb))
* **benchmarks:** compare allocation costs and fixed-work peak RSS ([8cd8bb1](https://github.com/elide-dev/trufflecel/commit/8cd8bb1c2304f38ff880830b7346f54834b39be1))
* **benchmarks:** measure interpreter execution and per-process peak RSS ([d3b1b0a](https://github.com/elide-dev/trufflecel/commit/d3b1b0adedf7e8c4bc79361026bddfb81304170b))
* **ci:** connect correctness builds to shared GCP cache ([#144](https://github.com/elide-dev/trufflecel/issues/144)) ([0321e99](https://github.com/elide-dev/trufflecel/commit/0321e990f29e548acde4156fae0e76a7071e6f2d))
* compare CEL compilation and evaluation on JVM and Native Image ([55c317b](https://github.com/elide-dev/trufflecel/commit/55c317b73a64abb12895789ba6dfc65fc62a9cb8))
* complete supported README capabilities ([#12](https://github.com/elide-dev/trufflecel/issues/12)) ([18d2828](https://github.com/elide-dev/trufflecel/commit/18d2828661212c13713f0ab4245b3a1c0fb009e9))
* **deps:** adopt TruffleData 0.11.0 and GraalVM elide.28 ([22ee29b](https://github.com/elide-dev/trufflecel/commit/22ee29b6643e13a1f961c5f89a2bb2abbfd10d0b))
* **deps:** adopt TruffleData 0.12.0 ([#148](https://github.com/elide-dev/trufflecel/issues/148)) ([5614487](https://github.com/elide-dev/trufflecel/commit/5614487793950bb22c98124db581ddf62e3c0c48))
* **deps:** adopt TruffleData 0.15.0 and Elide GraalVM .31 ([#210](https://github.com/elide-dev/trufflecel/issues/210)) ([a60a1ba](https://github.com/elide-dev/trufflecel/commit/a60a1ba460ff12cf84c82e068da7d9cdc2ba23bd))
* **deps:** adopt TruffleData 0.18.0 and Elide GraalVM .33 ([#213](https://github.com/elide-dev/trufflecel/issues/213)) ([a889a71](https://github.com/elide-dev/trufflecel/commit/a889a71465873ba4e601d060435b12f6d60f8529))
* dual-license TruffleCEL and establish community policies ([4a894f7](https://github.com/elide-dev/trufflecel/commit/4a894f704362ac5502a8b13adb667de717a6fb15))
* estimate conservative charged operation bounds ([d3da551](https://github.com/elide-dev/trufflecel/commit/d3da55118c471b0d3592fb9d5eb14992346e5211))
* evaluate cel.bind initializers lazily with lexical memoization ([fea121c](https://github.com/elide-dev/trufflecel/commit/fea121c597c83664f445e9060c06d95fef051d77))
* expose editable syntax trees and custom macro expansion ([394c2e3](https://github.com/elide-dev/trufflecel/commit/394c2e3a2197368daf5e59fed1e97341a9db3a63))
* expose protobuf contexts and typed field-mask projections ([523fe51](https://github.com/elide-dev/trufflecel/commit/523fe51c4ff67aaa380583704ed93a8fe5308a78))
* expose regex-only language options and qualify absent-JAR consumers ([3023a9e](https://github.com/elide-dev/trufflecel/commit/3023a9e571c8c1ce6008ef2eef657c7ef6c27952))
* expose Truffle instrumentation and publish memory benchmarks ([94e9738](https://github.com/elide-dev/trufflecel/commit/94e97383626701e94a3f3e678a630d117a516ec0))
* gate 0.10.0 on TruffleData and fix release staging paths ([6533b65](https://github.com/elide-dev/trufflecel/commit/6533b65dacfaa81cad5a961b08603d4d3af7f79c))
* gate next release on TruffleData 0.10.0 ([ee1cd05](https://github.com/elide-dev/trufflecel/commit/ee1cd0532de08cea3f36ebb327ac91ad6d5bf02a))
* gate next release on TruffleData 0.10.0 ([010c726](https://github.com/elide-dev/trufflecel/commit/010c7266e69ab3ffb9f841d293e8b74b2638c7ad))
* generate reflection-free POJO snapshot adapters ([1ce668c](https://github.com/elide-dev/trufflecel/commit/1ce668c2cc4a3e8438ef0a21b67283e629d22bb3))
* implement optional values and CEL comprehension and library extensions ([83bd243](https://github.com/elide-dev/trufflecel/commit/83bd243c767bca69e81e7bbaa6dcdd2cf8d84d62))
* import environment YAML and compile policy rules ([f6e639b](https://github.com/elide-dev/trufflecel/commit/f6e639bac9b11b354d2632880f0a0d4a78b9625e))
* integrate 0.10.0 functionality and qualified performance improvements ([586f720](https://github.com/elide-dev/trufflecel/commit/586f720bb57bf428e76dcc832e9a8f9a3f3dd3fc))
* integrate CEL parity and TruffleData 0.9.0 ([97bdb16](https://github.com/elide-dev/trufflecel/commit/97bdb161b59852655073067a397b996877690024))
* introduce TruffleCEL with Bazel CI and native benchmarks ([9af3c5c](https://github.com/elide-dev/trufflecel/commit/9af3c5c76a1437c6f6af8727e2768a62545d475f))
* null-mark production packages with JSpecify ([aa70282](https://github.com/elide-dev/trufflecel/commit/aa702820ad839f30f86704a1d345ae44b15b68b9))
* prepare protobuf evaluation and borrow stable inputs ([#16](https://github.com/elide-dev/trufflecel/issues/16)) ([4184ab2](https://github.com/elide-dev/trufflecel/commit/4184ab2271e1f24a42d8bc8ef0b685379976a652))
* preserve offsets for embedded CEL expressions ([38ac1d3](https://github.com/elide-dev/trufflecel/commit/38ac1d35fb30569e0890b89ef5a6816b119a2c56))
* recover checker diagnostics and copy compiler environments ([9e71449](https://github.com/elide-dev/trufflecel/commit/9e714497961b3c95dc9c8bed615c84510564913b))
* **release:** publish -javadoc.jar ([5b14df4](https://github.com/elide-dev/trufflecel/commit/5b14df498a5784424f26254976a26dda199ac1cb))
* resolve qualified unknown attributes across partial evaluations ([a948a46](https://github.com/elide-dev/trufflecel/commit/a948a464b398f36a7602947dc4d225a05b3e8b45))
* round-trip macro source and legacy AST schemas with parser recovery ([8b6d6a9](https://github.com/elide-dev/trufflecel/commit/8b6d6a93485b552c86f8b8b44bbf567b8fcc9735))
* support application validators over immutable syntax trees ([5818a47](https://github.com/elide-dev/trufflecel/commit/5818a4701d0877bc1631a22ab2c503939497720e))
* support per-call and non-strict function bindings ([f9fbe7d](https://github.com/elide-dev/trufflecel/commit/f9fbe7d5e027b393435c3cb06a6a094a985ca049))
* support the complete CEL conformance corpus with TruffleData 0.4.0 ([cc56b0a](https://github.com/elide-dev/trufflecel/commit/cc56b0a254a073ca851e3f45226436831aa86ed6))
* support TruffleRegex-only execution with optional RE2/J ([#64](https://github.com/elide-dev/trufflecel/issues/64)) ([b590049](https://github.com/elide-dev/trufflecel/commit/b59004987798267de9616cadcef512af7faf48fb))
* support TruffleRegex-only operation with optional RE2/J ([612e409](https://github.com/elide-dev/trufflecel/commit/612e4095f26cd86f5428520710e006d6d39544c8))


### Bug Fixes

* accept bounded long unary runs without consuming AST depth ([a705a45](https://github.com/elide-dev/trufflecel/commit/a705a452393e5310383043da5c564f717f1efdfd))
* adopt TruffleData alpha.3 and align protobuf publication dependencies ([483f85b](https://github.com/elide-dev/trufflecel/commit/483f85b307b2032ada93a7d66e857f1dfa4601fa))
* align Go SDK with updated Gazelle dependencies ([8e3d944](https://github.com/elide-dev/trufflecel/commit/8e3d94465e69c985d49bece5867f8f3c462e9ab5))
* assign unique IDs to macro-call metadata subtrees when freezing Ast ([#265](https://github.com/elide-dev/trufflecel/issues/265)) ([5fff380](https://github.com/elide-dev/trufflecel/commit/5fff380d627c99c675a6867f0b8cb24cd62fd653))
* **bench:** construct startup driver provenance with paths ([00c6f85](https://github.com/elide-dev/trufflecel/commit/00c6f8544dd96955298a5a1cf42e1500a221a78d))
* **bench:** initialize Gson's GenericArrayTypeImpl at build time for native images ([37de88c](https://github.com/elide-dev/trufflecel/commit/37de88cfb6a6a03e5728ed0d6f66f914de27e4e8))
* **benchmarks:** exclude environment setup from image frontend timings ([30f0426](https://github.com/elide-dev/trufflecel/commit/30f0426014ae4e6e9ace468b02785fa546cd792a))
* **benchmarks:** initialize upstream constants for image-build ASTs ([9af9ee6](https://github.com/elide-dev/trufflecel/commit/9af9ee6a0ae2bf6b2c6e15e2aca0d86e7d02cd19))
* **benchmarks:** materialize runfiles for local timing after RBE builds ([5cc4fe9](https://github.com/elide-dev/trufflecel/commit/5cc4fe934cb40aad17052144cc45819eb05d7cb0))
* bound CSE guest compilation and preserve cache costs ([c11a73c](https://github.com/elide-dev/trufflecel/commit/c11a73cd26fdc8d283b833f246b6027fb572fb3c))
* bound macro-expanded constant bytes in canonical AST import ([461df2a](https://github.com/elide-dev/trufflecel/commit/461df2aed8737b8a6ff8a3513006b1086cf720d4))
* bound numeric-key map construction under the evaluation budget ([#206](https://github.com/elide-dev/trufflecel/issues/206)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* bound policy condition analysis and preserve embedded source limits ([76dc117](https://github.com/elide-dev/trufflecel/commit/76dc117258eb827a82b58823ebca3dd57d2eaff8))
* bound regex nesting depth and convert StackOverflowError to CelException ([a5c2384](https://github.com/elide-dev/trufflecel/commit/a5c2384597675bcd839db5463d3e4d9c6c9d2650))
* bound sorting costs and isolate lexical size guarantees ([1b94b48](https://github.com/elide-dev/trufflecel/commit/1b94b4803084422e8cbe024fb915fad0fe781c0b))
* bound unary runs by source length rather than AST depth ([0a725a0](https://github.com/elide-dev/trufflecel/commit/0a725a04cdb650f595dd9afdd475e9157c4b7fba))
* bound unary runs by source length rather than AST depth ([84565c9](https://github.com/elide-dev/trufflecel/commit/84565c99b559be2055187a926bdc0578913725dd))
* bound yaml.encode re-parse and convert engine exceptions to CEL errors ([9742c0a](https://github.com/elide-dev/trufflecel/commit/9742c0a2ecdb83343d7e5362d2f2efe010b425bb))
* canonicalize absolute names during variable inference ([#257](https://github.com/elide-dev/trufflecel/issues/257)) ([62de82b](https://github.com/elide-dev/trufflecel/commit/62de82b0aa340fd8dfcb1cbb64c7b87dc5dcd81b))
* cap list concatenation result size to bound exponential-growth DoS ([#204](https://github.com/elide-dev/trufflecel/issues/204)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* charge and cap comprehension snapshot copies ([c47dd25](https://github.com/elide-dev/trufflecel/commit/c47dd25106b2d222efe196697cd94ef89469d87b))
* charge budget and cap result size for strings split ([#243](https://github.com/elide-dev/trufflecel/issues/243)) ([b42cea6](https://github.com/elide-dev/trufflecel/commit/b42cea6e76df4231c83ad73d160d1f73d61039d8))
* charge shared POJO snapshot nodes once per construct call ([#193](https://github.com/elide-dev/trufflecel/issues/193)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* charge string and bytes concatenation proportionally to result length ([86fb114](https://github.com/elide-dev/trufflecel/commit/86fb114699983ff48ba66721aec4cc9bd3153d8c))
* charge transformMapEntry per-entry ticks in CostEstimator ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* **ci:** create trufflecheck report directories ([04d0eb1](https://github.com/elide-dev/trufflecel/commit/04d0eb1bbf28c50a22690446c2dba17ec8d8bc51))
* **ci:** keep same-line findings and never upload partial scans ([03c1bd8](https://github.com/elide-dev/trufflecel/commit/03c1bd838c12fa8bbdddac9959f63a5f02da0f41))
* **ci:** use built-in token for Release Please and dispatch release checks ([3943aeb](https://github.com/elide-dev/trufflecel/commit/3943aeb870dda2340e4cb5873c5aa4e9acf246a8))
* classify host divide-by-zero as DIVIDE_BY_ZERO, not OVERFLOW ([#197](https://github.com/elide-dev/trufflecel/issues/197)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* classify polyglot guest exceptions by CelException code, not throw site ([3d19d11](https://github.com/elide-dev/trufflecel/commit/3d19d119a25ee488080bfb7707a49a552cdf6d01))
* clear code-scanning findings in host conversion and AST limit tests ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* compare protobuf equality under a single extension registry ([#199](https://github.com/elide-dev/trufflecel/issues/199)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* compare sibling protobuf values independent of operand order ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* compile decoded YAML flow scalars with mapped policy locations ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* construct native ARRAY fields from list values regardless of element signedness ([#207](https://github.com/elide-dev/trufflecel/issues/207)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* convert host Instant/Duration in polyglot bindings ([ef105c2](https://github.com/elide-dev/trufflecel/commit/ef105c2b154cd48f3df9db7626fbe617573ed3ad))
* convert leaves nested in polyglot-bound host containers ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* convert polyglot-bound host Map/List/arrays under default access ([#190](https://github.com/elide-dev/trufflecel/issues/190)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* decay same-name arity-mismatched custom types to dyn in CelType.join ([#187](https://github.com/elide-dev/trufflecel/issues/187)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* delegate protobuf extension presence checks to the producing adapter ([fab3495](https://github.com/elide-dev/trufflecel/commit/fab349527de20f0cb21e3918603e5d08f3b08e24))
* **deps:** align GraalVM toolchains and libraries with elide.23 ([97fee2e](https://github.com/elide-dev/trufflecel/commit/97fee2ec65a74e560aea3854100c4fc3b27559c6))
* **deps:** upgrade TruffleData to 0.1.0-alpha.4 ([676cf70](https://github.com/elide-dev/trufflecel/commit/676cf7067c0caca05b115219368169a3000dcaea))
* Detail bug-fix train with integration and review fixes ([#215](https://github.com/elide-dev/trufflecel/issues/215)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* enable strings join at version 0 for cel-go parity ([#259](https://github.com/elide-dev/trufflecel/issues/259)) ([8a28a66](https://github.com/elide-dev/trufflecel/commit/8a28a66c703f3558d4e43efb2821a79f423d33a5))
* encode lazy bindings explicitly in canonical expressions ([d049e73](https://github.com/elide-dev/trufflecel/commit/d049e731cb3da00b5ca3cbb4eb8d019fe660b2d9))
* enforce guest JIT compilation and allocation gates ([b695e4d](https://github.com/elide-dev/trufflecel/commit/b695e4d884bd86006c01464e29abba0fae7738e0))
* enforce string extension introduction versions ([ab90a70](https://github.com/elide-dev/trufflecel/commit/ab90a70df4dca6e4d4f51dd0ca27b3d950e96374))
* estimate string and bytes concatenation as unbounded ([#195](https://github.com/elide-dev/trufflecel/issues/195)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* expose source offset encoding on trace events ([be24c5f](https://github.com/elide-dev/trufflecel/commit/be24c5f04e7187425f3e080e000f170755e5cca2))
* gate cel.block/cel.index/cel.iterVar through LibraryPolicy ([2b55594](https://github.com/elide-dev/trufflecel/commit/2b555943a3dcc977c0245753037655ce703812b9))
* gate CSE export through LibraryPolicy for cel.block/cel.index ([#198](https://github.com/elide-dev/trufflecel/issues/198)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* honor environment maxAstNodes/maxDepth in canonical AST import ([#202](https://github.com/elide-dev/trufflecel/issues/202)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* include release gate in CI test runfiles ([85f6591](https://github.com/elide-dev/trufflecel/commit/85f6591be1c1efeef10566e33dd6d2234e0e06b4))
* include release gate in CI test runfiles ([3e138fd](https://github.com/elide-dev/trufflecel/commit/3e138fd039f0704a1443f599b3f4c7f6c0b8d83b))
* initialize canonical protobuf descriptors for native qualification ([8a656b7](https://github.com/elide-dev/trufflecel/commit/8a656b711217107b8eac9dad967c9cc877c18bb3))
* isolate lazy initializer locals from active body scopes ([60b09ad](https://github.com/elide-dev/trufflecel/commit/60b09adfa10412a5e26a9ba25e78c76c831f9df2))
* isolate partial attribute allocation from guest compilation ([7933ac5](https://github.com/elide-dev/trufflecel/commit/7933ac52d99fe23aa246cd3633ec317d8fe5c520))
* isolate primitive java arrays in activation snapshots ([#246](https://github.com/elide-dev/trufflecel/issues/246)) ([d76dddb](https://github.com/elide-dev/trufflecel/commit/d76dddb4dc465266b09a03e8ddf0e8350312487a))
* isolate source lookup and upgrade TruffleData to 0.6.0 ([#14](https://github.com/elide-dev/trufflecel/issues/14)) ([eddc898](https://github.com/elide-dev/trufflecel/commit/eddc89815c61f34a9b8d50b6d8c61591af06251b))
* keep absolute-name slicing outside native guest compilation ([8ab3abd](https://github.com/elide-dev/trufflecel/commit/8ab3abde9d27b47ed94a3587dd25fe4ad2e4134e))
* keep missing-ancestor errors on paths disjoint from deep unknowns ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* make generic host function type inference order-independent ([#255](https://github.com/elide-dev/trufflecel/issues/255)) ([c5bb11c](https://github.com/elide-dev/trufflecel/commit/c5bb11c3e000c3cf69bc6db8b68fe41e7ae7fa9f))
* make instrumented WriteNode scope pushes re-entrant safe ([#123](https://github.com/elide-dev/trufflecel/issues/123)) ([0eac1cc](https://github.com/elide-dev/trufflecel/commit/0eac1cc3b80afb729a8c47d809eeeb3f27a1b136)), refs [#95](https://github.com/elide-dev/trufflecel/issues/95)
* match unknown-attribute patterns against all container name candidates ([#256](https://github.com/elide-dev/trufflecel/issues/256)) ([4b6e116](https://github.com/elide-dev/trufflecel/commit/4b6e11674dcc210e4e279430666ee8c1acfe803f))
* merge per-iteration unknowns in canonical comprehensions ([#249](https://github.com/elide-dev/trufflecel/issues/249)) ([dbb7c5e](https://github.com/elide-dev/trufflecel/commit/dbb7c5e6173b3ef78b40feaba108dd144aff20a4))
* merge unknowns and defer errors in INDEX evaluation ([b70e2bf](https://github.com/elide-dev/trufflecel/commit/b70e2bfee2fe7b46c582ae87a33ed99eebd1640d))
* mirror runtime dispatch precedence for colliding host function names in checker ([96cdf92](https://github.com/elide-dev/trufflecel/commit/96cdf9243174ff15d4304616788a3b553127828b))
* normalize bare Java null in non-unsigned ARRAY construct path ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* normalize bare Java null in ProtobufType.construct ([#248](https://github.com/elide-dev/trufflecel/issues/248)) ([3dc78f9](https://github.com/elide-dev/trufflecel/commit/3dc78f90dfef12b861a10aa64f2325d602f34eb4))
* normalize bare Java null in unsigned ARRAY construct path ([#188](https://github.com/elide-dev/trufflecel/issues/188)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* normalize canonical operator names in YAML function declarations ([aca07d4](https://github.com/elide-dev/trufflecel/commit/aca07d4be5a0a5495d6413ee0130ea8331f5c89c))
* normalize OptionalValue payloads in the canonical constructor ([775e92b](https://github.com/elide-dev/trufflecel/commit/775e92b426292b6c7887254e782763fb9891b1e2))
* normalize polyglot-bound host byte arrays to CEL bytes ([4131b8d](https://github.com/elide-dev/trufflecel/commit/4131b8d91d09b7da0dc5871f6d03cfbb12bd8804))
* pass owned containers through optional wrappers without deep copy ([#254](https://github.com/elide-dev/trufflecel/issues/254)) ([34ea0fc](https://github.com/elide-dev/trufflecel/commit/34ea0fc0707c3ed6fce9875092cddb7293d8f325))
* plan builtin overload fallbacks before guest compilation ([cc6b04b](https://github.com/elide-dev/trufflecel/commit/cc6b04b2cad45ea1ac71cc25c4be6f42c2bdecca))
* point lexer syntax errors at the malformed literal start ([#244](https://github.com/elide-dev/trufflecel/issues/244)) ([f5fb664](https://github.com/elide-dev/trufflecel/commit/f5fb66417c412e99f451a74250ed2cfe6ad12fd1))
* preserve diagnostic offset encoding across canonical ASTs ([092fca6](https://github.com/elide-dev/trufflecel/commit/092fca62a33a942f77eadf790c8bfd127581480b))
* preserve environment declarations and exact configuration limits ([2fa4d50](https://github.com/elide-dev/trufflecel/commit/2fa4d50591c7331c925aca25cf40cfa27c07ec82))
* preserve IEEE NaN equality for POJO snapshots ([13aca08](https://github.com/elide-dev/trufflecel/commit/13aca08831933a27d8c9a8fe5d214dcca27700a7))
* preserve overload_id and call style in conformance Check ([b9b8f54](https://github.com/elide-dev/trufflecel/commit/b9b8f54fcdf164203c453c0ea2a4e22f2898d123))
* preserve policy results and source locations across configured environments ([58d872c](https://github.com/elide-dev/trufflecel/commit/58d872c292b021a91bb64223a024dd0c0464d347))
* preserve policy source locations for multi-line plain YAML scalars ([70a2427](https://github.com/elide-dev/trufflecel/commit/70a24273a711a2e52c268f05fba0b07a758a7540))
* preserve policy source locations for multi-line quoted YAML scalars ([#203](https://github.com/elide-dev/trufflecel/issues/203)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* preserve registered extensions in protobuf wildcard views ([1ceaa42](https://github.com/elide-dev/trufflecel/commit/1ceaa42ff0870a8deb75423db1ff36c02d2afebe))
* preserve source budget failures when replaying CSE costs ([8922b3f](https://github.com/elide-dev/trufflecel/commit/8922b3fdc7927359660684d709b0b8f0757e8605))
* preserve unavailable native diagnostic counters explicitly ([498ceda](https://github.com/elide-dev/trufflecel/commit/498ceda269ef215333ff3c97acc93785d4f3b4fe))
* preserve unknown-over-error precedence in object, list, and map literals ([fa9c5ec](https://github.com/elide-dev/trufflecel/commit/fa9c5ecd55178085110073319bb7157d4fdde803))
* preserve unsigned identity for native ARRAY element constraints ([1c4d5dd](https://github.com/elide-dev/trufflecel/commit/1c4d5dde36eca3a8ef45755ce46e22a6bd93aaca))
* **processor:** honor @CelField on record accessor methods ([#258](https://github.com/elide-dev/trufflecel/issues/258)) ([acc0601](https://github.com/elide-dev/trufflecel/commit/acc060188e1d56d4c3b14f6e2c8dbe2c80b4b8ca))
* **processor:** reject duplicate @CelPojo type names at compile time ([#191](https://github.com/elide-dev/trufflecel/issues/191)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* **processor:** skip unannotated bean getters on @CelPojo records ([#272](https://github.com/elide-dev/trufflecel/issues/272)) ([6d7d2be](https://github.com/elide-dev/trufflecel/commit/6d7d2becbf6809eb56c5ede40a56826768bff865))
* propagate nested Unknown through equality, membership, and set operators ([#263](https://github.com/elide-dev/trufflecel/issues/263)) ([6a58bf5](https://github.com/elide-dev/trufflecel/commit/6a58bf5132a8470172c850f371e02df2f089c37c))
* propagate Unknown sentinels in map keys through equality and membership ([#342](https://github.com/elide-dev/trufflecel/issues/342)) ([1cc00e7](https://github.com/elide-dev/trufflecel/commit/1cc00e7d0f30ccfb8c095ec2a0260ecd59ea057f))
* raise RESOURCE_EXHAUSTED for over-deep JSON parse input ([#262](https://github.com/elide-dev/trufflecel/issues/262)) ([1305cdc](https://github.com/elide-dev/trufflecel/commit/1305cdc8a2f1ef78d3892b7a9d5eee0fba19ceba))
* raise stackless exceptions on guest paths and scope host-only validation ([aa70282](https://github.com/elide-dev/trufflecel/commit/aa702820ad839f30f86704a1d345ae44b15b68b9))
* recognize all numeric wrappers in standard Any payloads ([62d37d7](https://github.com/elide-dev/trufflecel/commit/62d37d7af2e8f11cf42066b146b1d516eab4b15e))
* recover regex acceleration and bound cache eviction and failures ([4a1bbaa](https://github.com/elide-dev/trufflecel/commit/4a1bbaa793034f86d55d6e71dba1bc37950e625c))
* recover regex acceleration and harden bounded caches ([#65](https://github.com/elide-dev/trufflecel/issues/65)) ([6f6342d](https://github.com/elide-dev/trufflecel/commit/6f6342dc50f38799df038a0d1651e62f76d56ac1))
* refine adapter-typed constant arguments in checked overload selection ([#261](https://github.com/elide-dev/trufflecel/issues/261)) ([ac77079](https://github.com/elide-dev/trufflecel/commit/ac77079620d5dd8fdffd473ca72139cbf49bcda1))
* refine plan-time host overload matching through ObjectType adapters ([#208](https://github.com/elide-dev/trufflecel/issues/208)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* reject custom macros that re-enable a shadowed standard macro ([#252](https://github.com/elide-dev/trufflecel/issues/252)) ([b6d54fb](https://github.com/elide-dev/trufflecel/commit/b6d54fbe01cda32d89bb6baf11026207f4685e27))
* reject custom macros that shadow enabled standard macros ([927dfc4](https://github.com/elide-dev/trufflecel/commit/927dfc4f9615c0cbaea3c15f15968f095661a6e1))
* reject dotted/bare duplicate variable declarations in EnvironmentYaml ([#340](https://github.com/elide-dev/trufflecel/issues/340)) ([f67eb5f](https://github.com/elide-dev/trufflecel/commit/f67eb5f7f0d8f4e4a0dd3ee9b67bb4dbee85e877))
* reject field selection and has() on constructor-only well-known types ([#201](https://github.com/elide-dev/trufflecel/issues/201)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* reject inconsistent declared generic host function bindings ([eb7ea27](https://github.com/elide-dev/trufflecel/commit/eb7ea277db3ac0b16e528ecba60415fea0aee9d1))
* reject lossy AST source and type constant exports ([1007609](https://github.com/elide-dev/trufflecel/commit/1007609a98ec9cd2b4b6438754cf6115052ae7a5))
* reject map receivers in dynamic list sorting ([29b9a3c](https://github.com/elide-dev/trufflecel/commit/29b9a3c63ba12fa69d8f4b0e18087f373a71aa70))
* reject non-interchangeable duplicate partial resolutions ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* reject trailing separators in iteration-variable names when unparsing ([aa70282](https://github.com/elide-dev/trufflecel/commit/aa702820ad839f30f86704a1d345ae44b15b68b9))
* reject unreachable choices nested under unconditional aggregate subrules ([#264](https://github.com/elide-dev/trufflecel/issues/264)) ([c285c12](https://github.com/elide-dev/trufflecel/commit/c285c12db7bb7a078cac496510e25b2e11ae59c5))
* reject YAML variables that shadow host-declared variables in EnvironmentYaml.read ([#245](https://github.com/elide-dev/trufflecel/issues/245)) ([ed807ee](https://github.com/elide-dev/trufflecel/commit/ed807ee008d9a279763eb256bc7ca3b414f3b463))
* **release:** keep Bazel module version synchronized ([584d818](https://github.com/elide-dev/trufflecel/commit/584d8189a96033a0dc81d51c93e0ba92d69e7d05))
* **release:** keep Maven versions out of Bazel dependency resolution ([b27d974](https://github.com/elide-dev/trufflecel/commit/b27d974bab5602344fd4a2e7c3d414faa0391fe5))
* **release:** pin Release Please baseline after history rewrite ([53fd130](https://github.com/elide-dev/trufflecel/commit/53fd130b21febfef4d4c9aaff1b596a00c3e825c))
* **release:** set last-release-sha at the manifest root ([b486e68](https://github.com/elide-dev/trufflecel/commit/b486e686fef7d3f56b31bab4d717d536b65d1bc6))
* remap opaque dyn args in legacy host-overload accepts gate ([#189](https://github.com/elide-dev/trufflecel/issues/189)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* report constant-aggregate validator findings once at the defect ([b47ae2d](https://github.com/elide-dev/trufflecel/commit/b47ae2d676331a488933dafa84b5cd79094d560b))
* report no source section for synthetic (-1,-1) bindings ([#192](https://github.com/elide-dev/trufflecel/issues/192)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* resolve closed policy condition bindings before analysis ([c2c1eff](https://github.com/elide-dev/trufflecel/commit/c2c1effefd849b4eaea141da9fb3129bb17f7792))
* resolve container-qualified bindings for unchecked parsed eval ([#196](https://github.com/elide-dev/trufflecel/issues/196)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* resolve equivalent Long/UInt attribute keys independent of map order ([#205](https://github.com/elide-dev/trufflecel/issues/205)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* resolve integer lookups against host Double map keys ([#341](https://github.com/elide-dev/trufflecel/issues/341)) ([78b87f2](https://github.com/elide-dev/trufflecel/commit/78b87f2393d1ead2e39678488ba690a562251993))
* resolve partial attributes in cached expressions ([a95bd74](https://github.com/elide-dev/trufflecel/commit/a95bd74012098ba40c5481caa986d3efc6556db1))
* resolve related attributes independent of map iteration order ([522ad34](https://github.com/elide-dev/trufflecel/commit/522ad342ce1eb56989d462ad0ca790ab1cf520b6))
* resolve Truffle node static-analysis findings ([aa70282](https://github.com/elide-dev/trufflecel/commit/aa702820ad839f30f86704a1d345ae44b15b68b9))
* retain implicit policy condition findings after lowering ([b7d2c18](https://github.com/elide-dev/trufflecel/commit/b7d2c182d974854bf3db584ce182304d675f693f))
* retain source positions for exported CSE initializers ([92bf2c9](https://github.com/elide-dev/trufflecel/commit/92bf2c92be50b710d11b1e3eb715c9f3d8754afb))
* retain source provenance in editable ASTs ([bede44a](https://github.com/elide-dev/trufflecel/commit/bede44ab633ddcdc9836d4a150f1c41426ed9f7d))
* reuse an AST's configured limits when editing and freezing ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* round half away from zero without lossy double addition in math.round ([#200](https://github.com/elide-dev/trufflecel/issues/200)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* route list `in`, `distinct`, and list `==` through adapter-corrected equality ([#247](https://github.com/elide-dev/trufflecel/issues/247)) ([081723e](https://github.com/elide-dev/trufflecel/commit/081723ed8aa9bc435f3f082c4dc0183e2a0865a0))
* route missing POJO field reads through partial-eval carry ([#253](https://github.com/elide-dev/trufflecel/issues/253)) ([61c8f4d](https://github.com/elide-dev/trufflecel/commit/61c8f4df969f9401e8afeba06aca033959497868))
* sign release provenance under a project predicate type ([#151](https://github.com/elide-dev/trufflecel/issues/151)) ([1ce877a](https://github.com/elide-dev/trufflecel/commit/1ce877a95b1029467b7c4c5830245fb8b5afb47c))
* size transformMapEntry entries in the macro binder scope ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* skip adapter refinement for standard builtins in checker ([#273](https://github.com/elide-dev/trufflecel/issues/273)) ([4e1ee00](https://github.com/elide-dev/trufflecel/commit/4e1ee00cdbc2b5985ce917756417c92805061e3d))
* surface Unknown for deep partial-eval patterns with missing ancestors ([#194](https://github.com/elide-dev/trufflecel/issues/194)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* translate ill-typed well-known type construction to a CEL error ([#251](https://github.com/elide-dev/trufflecel/issues/251)) ([a92ea88](https://github.com/elide-dev/trufflecel/commit/a92ea885a8c62d2cf81f33b517c2179acf96377a))
* type nullable schema columns as wrappers instead of dyn ([175b0d2](https://github.com/elide-dev/trufflecel/commit/175b0d26e3749145307bcd03be24a0850fa41933))
* unify mixed numeric equality with ordering ([01d994c](https://github.com/elide-dev/trufflecel/commit/01d994c957379d830a1472ffb19ba26e52362b1a))
* validate edited macro shapes and preserve expansion source identity ([c1299d6](https://github.com/elide-dev/trufflecel/commit/c1299d679e0bf808ddf955d48c54f02e7f044e95))
* validate has macro argument is a field selection ([8005753](https://github.com/elide-dev/trufflecel/commit/800575344e046889fdce1a6c3c36aacabe843407))
* validate inherited POJO properties and owned snapshot bounds ([cc3c7eb](https://github.com/elide-dev/trufflecel/commit/cc3c7ebaf2c6436f783669216cb81f9be074064d))
* validate production protobuf against the complete CEL corpus ([f282431](https://github.com/elide-dev/trufflecel/commit/f2824313b67d836299b300cabfbcbb0df606bb65))
* validate protobuf Timestamp seconds range in WellKnownTypes.time ([66ba9a0](https://github.com/elide-dev/trufflecel/commit/66ba9a0c1e288c289b4f08c1f8702e93491e0b64))
* validate transformMap keys on the compiled fast path ([#250](https://github.com/elide-dev/trufflecel/issues/250)) ([63f4daf](https://github.com/elide-dev/trufflecel/commit/63f4daf624e1206859cc3a2c9ed3ef6195bf5be9))
* walk the container only for unchecked root references ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* yield Unknown for has() on missing map key under overlapping partial-eval pattern ([#260](https://github.com/elide-dev/trufflecel/issues/260)) ([0171879](https://github.com/elide-dev/trufflecel/commit/0171879e753a7aab18c6ca5912c12942b4ae8cd0))
* yield Unknown for proto.hasExt on unset extension under overlapping partial-eval pattern ([#339](https://github.com/elide-dev/trufflecel/issues/339)) ([c7f9edf](https://github.com/elide-dev/trufflecel/commit/c7f9edf9cfb71a77e9e6cd7d885b6f5000833092))


### Performance Improvements

* accelerate scoped constant matches with TruffleRegex ([c72467c](https://github.com/elide-dev/trufflecel/commit/c72467ce9f0cd488c5ed8f9959da19239ef9cf80))
* add representative CEL comparisons and cold evaluation curves ([1b611e8](https://github.com/elide-dev/trufflecel/commit/1b611e8e0cf8178ec25b9afb0928cedae864c0d3))
* allocate only the collections each comprehension needs ([75923fc](https://github.com/elide-dev/trufflecel/commit/75923fcda10eebfbd20aca87f3a75edc18174fab))
* avoid argument arrays for string predicates ([c41b8c4](https://github.com/elide-dev/trufflecel/commit/c41b8c4a18b3f2c3761a028dc86a25ece704f3ca))
* avoid unused parser allocations and planning walks ([944aa09](https://github.com/elide-dev/trufflecel/commit/944aa097bf88155c5d5a88e620c21d1303e8e00d))
* borrow stable input bindings during evaluation ([df1e6ca](https://github.com/elide-dev/trufflecel/commit/df1e6caeae4086a9c39204cf18ea71c17c2954c6))
* bound compilation work for scoped evaluations ([10d7338](https://github.com/elide-dev/trufflecel/commit/10d7338c93346a5fcb5b9bc92f826661d721f201))
* bound native comparison heaps and retain warmup follow-ups ([ce179a7](https://github.com/elide-dev/trufflecel/commit/ce179a733a769532bbac6ce7404a7e04e70f30d6))
* cache scoped regex dispatch without retaining program contexts ([c1b9905](https://github.com/elide-dev/trufflecel/commit/c1b9905bb1193e75117367f8e34e238e36c8b52b))
* compact ordinary evaluation contexts ([d5a5056](https://github.com/elide-dev/trufflecel/commit/d5a50564a8998e33c9ecd3acd0460354d1d843b4))
* count comprehension results without retaining lists ([d50fc0a](https://github.com/elide-dev/trufflecel/commit/d50fc0a3e5d63e492b1ad28db742fa4d14abf59c))
* decode owned protobuf bytes without cloning the wire buffer ([cb6f4a5](https://github.com/elide-dev/trufflecel/commit/cb6f4a5748a2612a992f57fc2475b439ae3a733c))
* eliminate eligible comprehension scope allocations ([3699390](https://github.com/elide-dev/trufflecel/commit/3699390fe0739f55f65d570dbc48fdb141a3389e))
* expand opt-in activation benchmarks to all representative workloads ([5dce347](https://github.com/elide-dev/trufflecel/commit/5dce34768c44c7089c23d20efa65c2c2cdbc8970))
* generate validated native profile comparison tables ([f4d87cd](https://github.com/elide-dev/trufflecel/commit/f4d87cd0b0f7a29111aeaa700d5b9ad418c4f10d))
* keep compiled error paths compiled ([#46](https://github.com/elide-dev/trufflecel/issues/46)) ([483b824](https://github.com/elide-dev/trufflecel/commit/483b82459761e36da2451941f32019269e14f8ba))
* keep missing-read carries off the compiled SELECT/INDEX fast path ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* let guest compilation eliminate evaluation contexts ([a3893a2](https://github.com/elide-dev/trufflecel/commit/a3893a2d2240fb0a4c8780a6827a705dc67b74b8))
* lower constant-right integer arithmetic chains ([a8c70c9](https://github.com/elide-dev/trufflecel/commit/a8c70c97ac50649afb826bb6ab2a3670bc68b327))
* prepare nested protobuf and well-known field access ([a883ebd](https://github.com/elide-dev/trufflecel/commit/a883ebd09c61ef6186e0c65bc26f5b40830e9471))
* prepare protobuf scalar reads and own collection storage ([e913723](https://github.com/elide-dev/trufflecel/commit/e91372348175f03b4f7ebfe049de0a2af5d4f567))
* preserve scalar allocation budgets with lazy lexical scopes ([3a3d9e8](https://github.com/elide-dev/trufflecel/commit/3a3d9e843c1bf13752e9825595d2ca0758a24fa7))
* **protobuf:** check ordinary message defaults in native storage ([c219916](https://github.com/elide-dev/trufflecel/commit/c21991654b577bb1a2f0a114a2247df8e88c7857))
* **protobuf:** check ordinary message defaults in native storage ([f84a5bc](https://github.com/elide-dev/trufflecel/commit/f84a5bc5af8fc6772e7e27325ec847069052fd77))
* **protobuf:** check ordinary message defaults in native storage ([335f2a2](https://github.com/elide-dev/trufflecel/commit/335f2a231456b630f76f1b98d9c652b88c89f315))
* qualify bounded native young generation and chart memory tradeoffs ([d78fd7c](https://github.com/elide-dev/trufflecel/commit/d78fd7cd7aadf23eee0e75759cbc9327fb74ce65))
* qualify native compiler and direct API startup profiles ([5026b05](https://github.com/elide-dev/trufflecel/commit/5026b05c69ce918152fcc3ccb1602d3e3e0c9ef9))
* qualify native heap profiles and cumulative evaluation cost ([ee30039](https://github.com/elide-dev/trufflecel/commit/ee300399ce7682d14f11ffaa4681cec1e58436cd))
* qualify native heap profiles and direct Java startup ([74b5259](https://github.com/elide-dev/trufflecel/commit/74b5259962c4ddd09ccf0e89d778b4131e13015f))
* qualify native heap profiles and direct Java startup ([#73](https://github.com/elide-dev/trufflecel/issues/73)) ([74b5259](https://github.com/elide-dev/trufflecel/commit/74b5259962c4ddd09ccf0e89d778b4131e13015f))
* reduce host map snapshot allocations ([3b9c011](https://github.com/elide-dev/trufflecel/commit/3b9c011e3c931299f3393ea56f0a4bbe8772ef39))
* reduce host map snapshot allocations ([25454aa](https://github.com/elide-dev/trufflecel/commit/25454aab447a64bb98b9d47927d2a3647a10125e))
* reduce host map snapshot allocations ([a543a12](https://github.com/elide-dev/trufflecel/commit/a543a12345e422a734f44406f4ad85f5b69f137b))
* reduce integer operator and input normalization allocations ([3d39ee3](https://github.com/elide-dev/trufflecel/commit/3d39ee3dca96a7e7f712ffe9219dffcbc1355414))
* reduce scalar interpreter dispatch and activation allocations ([a8acfee](https://github.com/elide-dev/trufflecel/commit/a8acfeea37d6dc3383637ef376d5b4c8dab93451))
* resolve extension dispatch while compiling CEL expressions ([85c73b9](https://github.com/elide-dev/trufflecel/commit/85c73b9c156b13bf760a6e4c5e60b271beb6900b))
* resolve local reads to lexical scope slots ([bdf05e0](https://github.com/elide-dev/trufflecel/commit/bdf05e0c1923e6c5e96513ff62ef43ca26681429))
* retain current native phase and startup baselines ([072f1e4](https://github.com/elide-dev/trufflecel/commit/072f1e42884a6964d574e11ab6a89575025b049b))
* retain native memory startup and cumulative-cost qualification ([c47d2e4](https://github.com/elide-dev/trufflecel/commit/c47d2e47a2de7892d2e685c9dbed373f5fb0cfb2))
* retain process ranges and validate complete measurement matrices ([8de3f7f](https://github.com/elide-dev/trufflecel/commit/8de3f7f756e43eac82e911e255c1fa1e28b18ef8))
* reuse exported protobuf messages during CEL equality ([7d609cb](https://github.com/elide-dev/trufflecel/commit/7d609cb13b06b02ec5008e2f945c75a9d2189643))
* reuse immutable compiler declarations ([653b11a](https://github.com/elide-dev/trufflecel/commit/653b11a9d205944bd695a8616e7da821c3130c37))
* reuse immutable scalar binding snapshots ([1735f05](https://github.com/elide-dev/trufflecel/commit/1735f05a40d0d7617bcd4484ef11f3116fcd748c))
* reuse lexer operator spellings ([a8338d7](https://github.com/elide-dev/trufflecel/commit/a8338d7ab65104be49e40577c5ef54a4713619d1))
* reuse owned snapshots for comprehension iteration ([104da42](https://github.com/elide-dev/trufflecel/commit/104da42d811b111c77b098887471d089a3bd26a6))
* **runtime:** avoid map iteration during object type dispatch ([558ec9f](https://github.com/elide-dev/trufflecel/commit/558ec9f101413211f842ee3db23bd8a2af8603b1))
* **runtime:** compact small activations and reuse default compiler environment ([f70a466](https://github.com/elide-dev/trufflecel/commit/f70a466aec52aa0ea7456a8bf16a507a2efffbd2))
* **runtime:** reduce field dispatch and numeric equality overhead ([7dede4d](https://github.com/elide-dev/trufflecel/commit/7dede4d2206381d487bc59c5946e1200cc60c72c))
* **runtime:** release planning metadata from cached programs ([9ef2a1a](https://github.com/elide-dev/trufflecel/commit/9ef2a1a2a9faf57bf6bc0a448ca66378ae5c1173))
* **runtime:** reuse local binding slots and defer scope allocation ([304bb7d](https://github.com/elide-dev/trufflecel/commit/304bb7d9fe7e3ae690ca0ecb82aca312db0d625e))
* share immutable binding layouts across program instances ([f1fed61](https://github.com/elide-dev/trufflecel/commit/f1fed6149ddb6ffb3cea9ac4ebad5fdb9f8b5080))
* size binding conversion caches by referenced variables ([1c83274](https://github.com/elide-dev/trufflecel/commit/1c8327482e6225290aaa09ba7b34f695b21721ff))
* skip constructor-only adapters during runtime dispatch ([9568284](https://github.com/elide-dev/trufflecel/commit/9568284f760a3fdb30cd3eadbe8f01d9684ad595))
* use checked identifiers for single-binding lookup ([b09cb8d](https://github.com/elide-dev/trufflecel/commit/b09cb8dd1048fce4bc763bdcd51e394a072962db))
* validate small scalar activations without iterators ([5bdc2e0](https://github.com/elide-dev/trufflecel/commit/5bdc2e0a0dcec53fc45b50ac17c05874c92d3caa))


### Reverts

* remove cached regex adapter after performance qualification ([11a78ba](https://github.com/elide-dev/trufflecel/commit/11a78ba26bc1972a5208e646167372cf58bcaafe))


### Documentation

* document explicit dependency for compatibility regex ([5a0ea2c](https://github.com/elide-dev/trufflecel/commit/5a0ea2cf98d158a3c4a4a08fcf1261418978a801))
* point the README quick start at 0.17.0 ([644faf1](https://github.com/elide-dev/trufflecel/commit/644faf16b9574515c1403c7b23e6f491ac2a8888))


### Build System

* **deps:** adopt TruffleData 0.14.0 ([d273016](https://github.com/elide-dev/trufflecel/commit/d273016aece866d9fbebe3c4860f8fea170efc73))
* upgrade TruffleData to 0.7.0 ([0f6cbf5](https://github.com/elide-dev/trufflecel/commit/0f6cbf59987c7af5d31a18a605f5ab97addcee8a))
* upgrade TruffleData to 0.8.0 and refresh dependencies ([#21](https://github.com/elide-dev/trufflecel/issues/21)) ([3f7b6c1](https://github.com/elide-dev/trufflecel/commit/3f7b6c1954752cdbb5a4bf495e72ba965d846287))

## [0.18.0](https://github.com/elide-dev/trufflecel/compare/v0.17.0...v0.18.0) (2026-12-17)


### Features

* add binding validation, integrate CEL fixes and upgrade GraalVM and TruffleData ([#333](https://github.com/elide-dev/trufflecel/issues/333)) ([7acd48e](https://github.com/elide-dev/trufflecel/commit/7acd48e056f9548cbc8afa304d1c607ef842eb00))


### Bug Fixes

* match unknown-attribute patterns against all container name candidates ([#256](https://github.com/elide-dev/trufflecel/issues/256)) ([4b6e116](https://github.com/elide-dev/trufflecel/commit/4b6e11674dcc210e4e279430666ee8c1acfe803f))
* propagate Unknown sentinels in map keys through equality and membership ([#342](https://github.com/elide-dev/trufflecel/issues/342)) ([1cc00e7](https://github.com/elide-dev/trufflecel/commit/1cc00e7d0f30ccfb8c095ec2a0260ecd59ea057f))
* reject dotted/bare duplicate variable declarations in EnvironmentYaml ([#340](https://github.com/elide-dev/trufflecel/issues/340)) ([f67eb5f](https://github.com/elide-dev/trufflecel/commit/f67eb5f7f0d8f4e4a0dd3ee9b67bb4dbee85e877))
* resolve integer lookups against host Double map keys ([#341](https://github.com/elide-dev/trufflecel/issues/341)) ([78b87f2](https://github.com/elide-dev/trufflecel/commit/78b87f2393d1ead2e39678488ba690a562251993))
* yield Unknown for proto.hasExt on unset extension under overlapping partial-eval pattern ([#339](https://github.com/elide-dev/trufflecel/issues/339)) ([c7f9edf](https://github.com/elide-dev/trufflecel/commit/c7f9edf9cfb71a77e9e6cd7d885b6f5000833092))

## [0.17.0](https://github.com/elide-dev/trufflecel/compare/v0.16.0...v0.17.0) (2026-12-10)


### Bug Fixes

* assign unique IDs to macro-call metadata subtrees when freezing Ast ([#265](https://github.com/elide-dev/trufflecel/issues/265)) ([5fff380](https://github.com/elide-dev/trufflecel/commit/5fff380d627c99c675a6867f0b8cb24cd62fd653))
* **bench:** initialize Gson's GenericArrayTypeImpl at build time for native images ([37de88c](https://github.com/elide-dev/trufflecel/commit/37de88cfb6a6a03e5728ed0d6f66f914de27e4e8))
* canonicalize absolute names during variable inference ([#257](https://github.com/elide-dev/trufflecel/issues/257)) ([62de82b](https://github.com/elide-dev/trufflecel/commit/62de82b0aa340fd8dfcb1cbb64c7b87dc5dcd81b))
* charge budget and cap result size for strings split ([#243](https://github.com/elide-dev/trufflecel/issues/243)) ([b42cea6](https://github.com/elide-dev/trufflecel/commit/b42cea6e76df4231c83ad73d160d1f73d61039d8))
* enable strings join at version 0 for cel-go parity ([#259](https://github.com/elide-dev/trufflecel/issues/259)) ([8a28a66](https://github.com/elide-dev/trufflecel/commit/8a28a66c703f3558d4e43efb2821a79f423d33a5))
* isolate primitive java arrays in activation snapshots ([#246](https://github.com/elide-dev/trufflecel/issues/246)) ([d76dddb](https://github.com/elide-dev/trufflecel/commit/d76dddb4dc465266b09a03e8ddf0e8350312487a))
* make generic host function type inference order-independent ([#255](https://github.com/elide-dev/trufflecel/issues/255)) ([c5bb11c](https://github.com/elide-dev/trufflecel/commit/c5bb11c3e000c3cf69bc6db8b68fe41e7ae7fa9f))
* merge per-iteration unknowns in canonical comprehensions ([#249](https://github.com/elide-dev/trufflecel/issues/249)) ([dbb7c5e](https://github.com/elide-dev/trufflecel/commit/dbb7c5e6173b3ef78b40feaba108dd144aff20a4))
* normalize bare Java null in ProtobufType.construct ([#248](https://github.com/elide-dev/trufflecel/issues/248)) ([3dc78f9](https://github.com/elide-dev/trufflecel/commit/3dc78f90dfef12b861a10aa64f2325d602f34eb4))
* pass owned containers through optional wrappers without deep copy ([#254](https://github.com/elide-dev/trufflecel/issues/254)) ([34ea0fc](https://github.com/elide-dev/trufflecel/commit/34ea0fc0707c3ed6fce9875092cddb7293d8f325))
* point lexer syntax errors at the malformed literal start ([#244](https://github.com/elide-dev/trufflecel/issues/244)) ([f5fb664](https://github.com/elide-dev/trufflecel/commit/f5fb66417c412e99f451a74250ed2cfe6ad12fd1))
* **processor:** honor @CelField on record accessor methods ([#258](https://github.com/elide-dev/trufflecel/issues/258)) ([acc0601](https://github.com/elide-dev/trufflecel/commit/acc060188e1d56d4c3b14f6e2c8dbe2c80b4b8ca))
* **processor:** skip unannotated bean getters on @CelPojo records ([#272](https://github.com/elide-dev/trufflecel/issues/272)) ([6d7d2be](https://github.com/elide-dev/trufflecel/commit/6d7d2becbf6809eb56c5ede40a56826768bff865))
* propagate nested Unknown through equality, membership, and set operators ([#263](https://github.com/elide-dev/trufflecel/issues/263)) ([6a58bf5](https://github.com/elide-dev/trufflecel/commit/6a58bf5132a8470172c850f371e02df2f089c37c))
* raise RESOURCE_EXHAUSTED for over-deep JSON parse input ([#262](https://github.com/elide-dev/trufflecel/issues/262)) ([1305cdc](https://github.com/elide-dev/trufflecel/commit/1305cdc8a2f1ef78d3892b7a9d5eee0fba19ceba))
* refine adapter-typed constant arguments in checked overload selection ([#261](https://github.com/elide-dev/trufflecel/issues/261)) ([ac77079](https://github.com/elide-dev/trufflecel/commit/ac77079620d5dd8fdffd473ca72139cbf49bcda1))
* reject custom macros that re-enable a shadowed standard macro ([#252](https://github.com/elide-dev/trufflecel/issues/252)) ([b6d54fb](https://github.com/elide-dev/trufflecel/commit/b6d54fbe01cda32d89bb6baf11026207f4685e27))
* reject unreachable choices nested under unconditional aggregate subrules ([#264](https://github.com/elide-dev/trufflecel/issues/264)) ([c285c12](https://github.com/elide-dev/trufflecel/commit/c285c12db7bb7a078cac496510e25b2e11ae59c5))
* reject YAML variables that shadow host-declared variables in EnvironmentYaml.read ([#245](https://github.com/elide-dev/trufflecel/issues/245)) ([ed807ee](https://github.com/elide-dev/trufflecel/commit/ed807ee008d9a279763eb256bc7ca3b414f3b463))
* route list `in`, `distinct`, and list `==` through adapter-corrected equality ([#247](https://github.com/elide-dev/trufflecel/issues/247)) ([081723e](https://github.com/elide-dev/trufflecel/commit/081723ed8aa9bc435f3f082c4dc0183e2a0865a0))
* route missing POJO field reads through partial-eval carry ([#253](https://github.com/elide-dev/trufflecel/issues/253)) ([61c8f4d](https://github.com/elide-dev/trufflecel/commit/61c8f4df969f9401e8afeba06aca033959497868))
* skip adapter refinement for standard builtins in checker ([#273](https://github.com/elide-dev/trufflecel/issues/273)) ([4e1ee00](https://github.com/elide-dev/trufflecel/commit/4e1ee00cdbc2b5985ce917756417c92805061e3d))
* translate ill-typed well-known type construction to a CEL error ([#251](https://github.com/elide-dev/trufflecel/issues/251)) ([a92ea88](https://github.com/elide-dev/trufflecel/commit/a92ea885a8c62d2cf81f33b517c2179acf96377a))
* validate transformMap keys on the compiled fast path ([#250](https://github.com/elide-dev/trufflecel/issues/250)) ([63f4daf](https://github.com/elide-dev/trufflecel/commit/63f4daf624e1206859cc3a2c9ed3ef6195bf5be9))
* yield Unknown for has() on missing map key under overlapping partial-eval pattern ([#260](https://github.com/elide-dev/trufflecel/issues/260)) ([0171879](https://github.com/elide-dev/trufflecel/commit/0171879e753a7aab18c6ca5912c12942b4ae8cd0))


### Documentation

* point the README quick start at 0.17.0 ([644faf1](https://github.com/elide-dev/trufflecel/commit/644faf16b9574515c1403c7b23e6f491ac2a8888))

## [0.16.0](https://github.com/elide-dev/trufflecel/compare/v0.15.0...v0.16.0) (2026-11-28)


### Features

* API reference with elide-dev/doclet, -javadoc.jar and GitHub Pages ([#216](https://github.com/elide-dev/trufflecel/issues/216)) ([5b14df4](https://github.com/elide-dev/trufflecel/commit/5b14df498a5784424f26254976a26dda199ac1cb))
* null-mark production packages with JSpecify ([aa70282](https://github.com/elide-dev/trufflecel/commit/aa702820ad839f30f86704a1d345ae44b15b68b9))
* **release:** publish -javadoc.jar ([5b14df4](https://github.com/elide-dev/trufflecel/commit/5b14df498a5784424f26254976a26dda199ac1cb))


### Bug Fixes

* bound numeric-key map construction under the evaluation budget ([#206](https://github.com/elide-dev/trufflecel/issues/206)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* cap list concatenation result size to bound exponential-growth DoS ([#204](https://github.com/elide-dev/trufflecel/issues/204)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* charge shared POJO snapshot nodes once per construct call ([#193](https://github.com/elide-dev/trufflecel/issues/193)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* charge transformMapEntry per-entry ticks in CostEstimator ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* classify host divide-by-zero as DIVIDE_BY_ZERO, not OVERFLOW ([#197](https://github.com/elide-dev/trufflecel/issues/197)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* clear code-scanning findings in host conversion and AST limit tests ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* compare protobuf equality under a single extension registry ([#199](https://github.com/elide-dev/trufflecel/issues/199)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* compare sibling protobuf values independent of operand order ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* compile decoded YAML flow scalars with mapped policy locations ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* construct native ARRAY fields from list values regardless of element signedness ([#207](https://github.com/elide-dev/trufflecel/issues/207)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* convert leaves nested in polyglot-bound host containers ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* convert polyglot-bound host Map/List/arrays under default access ([#190](https://github.com/elide-dev/trufflecel/issues/190)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* decay same-name arity-mismatched custom types to dyn in CelType.join ([#187](https://github.com/elide-dev/trufflecel/issues/187)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* Detail bug-fix train with integration and review fixes ([#215](https://github.com/elide-dev/trufflecel/issues/215)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* estimate string and bytes concatenation as unbounded ([#195](https://github.com/elide-dev/trufflecel/issues/195)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* gate CSE export through LibraryPolicy for cel.block/cel.index ([#198](https://github.com/elide-dev/trufflecel/issues/198)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* honor environment maxAstNodes/maxDepth in canonical AST import ([#202](https://github.com/elide-dev/trufflecel/issues/202)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* keep missing-ancestor errors on paths disjoint from deep unknowns ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* normalize bare Java null in non-unsigned ARRAY construct path ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* normalize bare Java null in unsigned ARRAY construct path ([#188](https://github.com/elide-dev/trufflecel/issues/188)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* preserve policy source locations for multi-line quoted YAML scalars ([#203](https://github.com/elide-dev/trufflecel/issues/203)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* **processor:** reject duplicate @CelPojo type names at compile time ([#191](https://github.com/elide-dev/trufflecel/issues/191)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* raise stackless exceptions on guest paths and scope host-only validation ([aa70282](https://github.com/elide-dev/trufflecel/commit/aa702820ad839f30f86704a1d345ae44b15b68b9))
* refine plan-time host overload matching through ObjectType adapters ([#208](https://github.com/elide-dev/trufflecel/issues/208)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* reject field selection and has() on constructor-only well-known types ([#201](https://github.com/elide-dev/trufflecel/issues/201)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* reject non-interchangeable duplicate partial resolutions ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* reject trailing separators in iteration-variable names when unparsing ([aa70282](https://github.com/elide-dev/trufflecel/commit/aa702820ad839f30f86704a1d345ae44b15b68b9))
* remap opaque dyn args in legacy host-overload accepts gate ([#189](https://github.com/elide-dev/trufflecel/issues/189)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* report no source section for synthetic (-1,-1) bindings ([#192](https://github.com/elide-dev/trufflecel/issues/192)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* resolve container-qualified bindings for unchecked parsed eval ([#196](https://github.com/elide-dev/trufflecel/issues/196)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* resolve equivalent Long/UInt attribute keys independent of map order ([#205](https://github.com/elide-dev/trufflecel/issues/205)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* resolve Truffle node static-analysis findings ([aa70282](https://github.com/elide-dev/trufflecel/commit/aa702820ad839f30f86704a1d345ae44b15b68b9))
* reuse an AST's configured limits when editing and freezing ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* round half away from zero without lossy double addition in math.round ([#200](https://github.com/elide-dev/trufflecel/issues/200)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* size transformMapEntry entries in the macro binder scope ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* surface Unknown for deep partial-eval patterns with missing ancestors ([#194](https://github.com/elide-dev/trufflecel/issues/194)) ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))
* walk the container only for unchecked root references ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))


### Performance Improvements

* keep missing-read carries off the compiled SELECT/INDEX fast path ([874f861](https://github.com/elide-dev/trufflecel/commit/874f861635897e2dc645d0593ebe00facd478cbb))

## [0.15.0](https://github.com/elide-dev/trufflecel/compare/v0.14.0...v0.15.0) (2026-11-28)


### Features

* **deps:** adopt TruffleData 0.18.0 and Elide GraalVM .33 ([#213](https://github.com/elide-dev/trufflecel/issues/213)) ([a889a71](https://github.com/elide-dev/trufflecel/commit/a889a71465873ba4e601d060435b12f6d60f8529))

## [0.14.0](https://github.com/elide-dev/trufflecel/compare/v0.13.0...v0.14.0) (2026-11-20)


### Features

* **deps:** adopt TruffleData 0.15.0 and Elide GraalVM .31 ([#210](https://github.com/elide-dev/trufflecel/issues/210)) ([a60a1ba](https://github.com/elide-dev/trufflecel/commit/a60a1ba460ff12cf84c82e068da7d9cdc2ba23bd))

## [0.13.0](https://github.com/elide-dev/trufflecel/compare/v0.12.1...v0.13.0) (2026-11-17)


### Bug Fixes

* **ci:** create trufflecheck report directories ([04d0eb1](https://github.com/elide-dev/trufflecel/commit/04d0eb1bbf28c50a22690446c2dba17ec8d8bc51))
* **ci:** keep same-line findings and never upload partial scans ([03c1bd8](https://github.com/elide-dev/trufflecel/commit/03c1bd838c12fa8bbdddac9959f63a5f02da0f41))


### Build System

* **deps:** adopt TruffleData 0.14.0 ([d273016](https://github.com/elide-dev/trufflecel/commit/d273016aece866d9fbebe3c4860f8fea170efc73))

## [0.12.1](https://github.com/elide-dev/trufflecel/compare/v0.12.0...v0.12.1) (2026-11-13)


### Bug Fixes

* bound macro-expanded constant bytes in canonical AST import ([461df2a](https://github.com/elide-dev/trufflecel/commit/461df2aed8737b8a6ff8a3513006b1086cf720d4))
* bound regex nesting depth and convert StackOverflowError to CelException ([a5c2384](https://github.com/elide-dev/trufflecel/commit/a5c2384597675bcd839db5463d3e4d9c6c9d2650))
* bound yaml.encode re-parse and convert engine exceptions to CEL errors ([9742c0a](https://github.com/elide-dev/trufflecel/commit/9742c0a2ecdb83343d7e5362d2f2efe010b425bb))
* charge and cap comprehension snapshot copies ([c47dd25](https://github.com/elide-dev/trufflecel/commit/c47dd25106b2d222efe196697cd94ef89469d87b))
* charge string and bytes concatenation proportionally to result length ([86fb114](https://github.com/elide-dev/trufflecel/commit/86fb114699983ff48ba66721aec4cc9bd3153d8c))
* classify polyglot guest exceptions by CelException code, not throw site ([3d19d11](https://github.com/elide-dev/trufflecel/commit/3d19d119a25ee488080bfb7707a49a552cdf6d01))
* convert host Instant/Duration in polyglot bindings ([ef105c2](https://github.com/elide-dev/trufflecel/commit/ef105c2b154cd48f3df9db7626fbe617573ed3ad))
* delegate protobuf extension presence checks to the producing adapter ([fab3495](https://github.com/elide-dev/trufflecel/commit/fab349527de20f0cb21e3918603e5d08f3b08e24))
* gate cel.block/cel.index/cel.iterVar through LibraryPolicy ([2b55594](https://github.com/elide-dev/trufflecel/commit/2b555943a3dcc977c0245753037655ce703812b9))
* merge unknowns and defer errors in INDEX evaluation ([b70e2bf](https://github.com/elide-dev/trufflecel/commit/b70e2bfee2fe7b46c582ae87a33ed99eebd1640d))
* mirror runtime dispatch precedence for colliding host function names in checker ([96cdf92](https://github.com/elide-dev/trufflecel/commit/96cdf9243174ff15d4304616788a3b553127828b))
* normalize canonical operator names in YAML function declarations ([aca07d4](https://github.com/elide-dev/trufflecel/commit/aca07d4be5a0a5495d6413ee0130ea8331f5c89c))
* normalize OptionalValue payloads in the canonical constructor ([775e92b](https://github.com/elide-dev/trufflecel/commit/775e92b426292b6c7887254e782763fb9891b1e2))
* normalize polyglot-bound host byte arrays to CEL bytes ([4131b8d](https://github.com/elide-dev/trufflecel/commit/4131b8d91d09b7da0dc5871f6d03cfbb12bd8804))
* preserve IEEE NaN equality for POJO snapshots ([13aca08](https://github.com/elide-dev/trufflecel/commit/13aca08831933a27d8c9a8fe5d214dcca27700a7))
* preserve overload_id and call style in conformance Check ([b9b8f54](https://github.com/elide-dev/trufflecel/commit/b9b8f54fcdf164203c453c0ea2a4e22f2898d123))
* preserve policy source locations for multi-line plain YAML scalars ([70a2427](https://github.com/elide-dev/trufflecel/commit/70a24273a711a2e52c268f05fba0b07a758a7540))
* preserve unknown-over-error precedence in object, list, and map literals ([fa9c5ec](https://github.com/elide-dev/trufflecel/commit/fa9c5ecd55178085110073319bb7157d4fdde803))
* preserve unsigned identity for native ARRAY element constraints ([1c4d5dd](https://github.com/elide-dev/trufflecel/commit/1c4d5dde36eca3a8ef45755ce46e22a6bd93aaca))
* reject custom macros that shadow enabled standard macros ([927dfc4](https://github.com/elide-dev/trufflecel/commit/927dfc4f9615c0cbaea3c15f15968f095661a6e1))
* reject inconsistent declared generic host function bindings ([eb7ea27](https://github.com/elide-dev/trufflecel/commit/eb7ea277db3ac0b16e528ecba60415fea0aee9d1))
* **release:** pin Release Please baseline after history rewrite ([53fd130](https://github.com/elide-dev/trufflecel/commit/53fd130b21febfef4d4c9aaff1b596a00c3e825c))
* **release:** set last-release-sha at the manifest root ([b486e68](https://github.com/elide-dev/trufflecel/commit/b486e686fef7d3f56b31bab4d717d536b65d1bc6))
* report constant-aggregate validator findings once at the defect ([b47ae2d](https://github.com/elide-dev/trufflecel/commit/b47ae2d676331a488933dafa84b5cd79094d560b))
* resolve related attributes independent of map iteration order ([522ad34](https://github.com/elide-dev/trufflecel/commit/522ad342ce1eb56989d462ad0ca790ab1cf520b6))
* sign release provenance under a project predicate type ([#151](https://github.com/elide-dev/trufflecel/issues/151)) ([1ce877a](https://github.com/elide-dev/trufflecel/commit/1ce877a95b1029467b7c4c5830245fb8b5afb47c))
* type nullable schema columns as wrappers instead of dyn ([175b0d2](https://github.com/elide-dev/trufflecel/commit/175b0d26e3749145307bcd03be24a0850fa41933))
* unify mixed numeric equality with ordering ([01d994c](https://github.com/elide-dev/trufflecel/commit/01d994c957379d830a1472ffb19ba26e52362b1a))
* validate has macro argument is a field selection ([8005753](https://github.com/elide-dev/trufflecel/commit/800575344e046889fdce1a6c3c36aacabe843407))
* validate protobuf Timestamp seconds range in WellKnownTypes.time ([66ba9a0](https://github.com/elide-dev/trufflecel/commit/66ba9a0c1e288c289b4f08c1f8702e93491e0b64))

## [0.12.0](https://github.com/elide-dev/trufflecel/compare/v0.11.0...v0.12.0) (2026-11-12)


### Features

* **ci:** connect correctness builds to shared GCP cache ([#144](https://github.com/elide-dev/trufflecel/issues/144)) ([9705809](https://github.com/elide-dev/trufflecel/commit/9705809176f53c61a7fd8e91d2501a9df50af192))
* **deps:** adopt TruffleData 0.12.0 ([#148](https://github.com/elide-dev/trufflecel/issues/148)) ([c7156ce](https://github.com/elide-dev/trufflecel/commit/c7156ceff282a909782987ef16dc62eeb81033bb))


### Bug Fixes

* make instrumented WriteNode scope pushes re-entrant safe ([#123](https://github.com/elide-dev/trufflecel/issues/123)) ([7049577](https://github.com/elide-dev/trufflecel/commit/70495778e81c93bcfa996fb7264b563c02a7da30)), closes [#95](https://github.com/elide-dev/trufflecel/issues/95)

## [0.11.0](https://github.com/elide-dev/trufflecel/compare/v0.10.0...v0.11.0) (2026-11-10)

TruffleCEL 0.11.0 adopts TruffleData 0.11.0 and Elide GraalVM 25.5.5-elide.28.
Java 25 remains required. All four Maven modules release together: core, protobuf,
JSON, and the generated-adapter annotation processor.

TruffleData 0.11.0 was built with Myna 0.16.0. TruffleCEL has no direct Myna
artifact dependency and does not enable TruffleData's optional Myna cells routes.
Use the matching GraalVM .28 Maven repository and runtime when upgrading.

The benchmark charts and native-profile investigations retained in this release
were measured with their recorded earlier dependency versions. They are not
performance measurements of the new 0.11.0 dependency combination.



### Features

* **deps:** adopt TruffleData 0.11.0 and GraalVM elide.28 ([fd7bbaa](https://github.com/elide-dev/trufflecel/commit/fd7bbaa1a698c86e6edd3297457d9af47a1cf9e7))


### Benchmark documentation

* generate validated native profile comparison tables ([21db3c9](https://github.com/elide-dev/trufflecel/commit/21db3c92d0459a9d64dccf154fd8f3cd2d4efe75))
* qualify bounded native young generation and chart memory tradeoffs ([bfebb00](https://github.com/elide-dev/trufflecel/commit/bfebb00c9383d323167fca5b23da4fb011d143ca))
* qualify native compiler and direct API startup profiles ([9abd196](https://github.com/elide-dev/trufflecel/commit/9abd196e448c06f89299dfd451760de4d01db5f4))
* qualify native heap profiles and cumulative evaluation cost ([3f9d5ae](https://github.com/elide-dev/trufflecel/commit/3f9d5aec8156e543166ad33fcc46716592d7761d))
* qualify native heap profiles and direct Java startup ([#73](https://github.com/elide-dev/trufflecel/issues/73)) ([d7c6a8f](https://github.com/elide-dev/trufflecel/commit/d7c6a8f73f5e4116692a9ae06771cf5f76a66ece))
* retain current native phase and startup baselines ([435d0ae](https://github.com/elide-dev/trufflecel/commit/435d0aefe1b311d1b1d13789a81e02e92934d319))
* retain native memory startup and cumulative-cost qualification ([4a26a36](https://github.com/elide-dev/trufflecel/commit/4a26a363c0a8887c801e674961824bec7bd04519))

## [0.10.0](https://github.com/elide-dev/trufflecel/compare/v0.9.0...v0.10.0) (2026-11-09)

TruffleCEL 0.10.0 adopts published TruffleData 0.10.0 and completes this wave of
CEL tooling, embedding APIs, allocation reductions and regex hardening. Java 25
and Elide GraalVM 25.5.5-elide.27 remain the runtime baseline. All four Maven modules
release together: core, protobuf, JSON and the generated-adapter annotation processor.

### Compatibility

RE2/J is now an **optional Maven dependency**. Compatibility-mode consumers must
explicitly declare `com.google.re2j:re2j:1.8`. Applications that accept the supported
TruffleRegex subset can opt into `Cel.newBuilder().truffleRegexOnly(limit)` or the
matching Polyglot options and omit RE2/J entirely. JVM and Native Image packaged
consumers verify matching and guest compilation with the JAR physically absent.
See [integration and regex policy](https://github.com/elide-dev/trufflecel/blob/v0.10.0/docs/INTEGRATION.md).

### Functionality and fixes

- Editable syntax trees, custom macros, parser/checker recovery, canonical AST
  interchange, copied compiler environments and application validators.
- Lazy lexical bindings, opt-in common-subexpression elimination, conservative
  charged-operation bounds, field-level partial evaluation and qualified unknowns.
- Environment YAML, CEL Policy compilation, embedded source offsets, source-level
  tracing, asynchronous evaluation and per-call/non-strict function bindings.
- Reflection-free generated POJO/JavaBean/record snapshots, protobuf contexts and
  typed field-mask projections, with bounded owned snapshots and preserved extensions.
- Correctness fixes for diagnostic/source provenance, sorting budgets, policy
  conditions, AST round trips, long unary runs and native guest-compilation boundaries.
- Constant regex acceleration recovers after weak-handle collection in its owner
  context. Bounded caches evict one entry at a time and cache syntax-failure data
  without retaining exception stacks or weakening per-caller limits.

### Performance and qualification

Evaluation contexts, binding conversion caches, shared layouts, cached-program
metadata, map snapshots and protobuf wire ingestion use less allocation or retained
storage in their documented comparisons. Scoped TruffleRegex accelerates constant
matches while retaining the tested compatibility fallback.

[Fresh release measurements and charts](https://github.com/elide-dev/trufflecel/blob/v0.10.0/docs/benchmarks/release-0.10.0-20261109/README.md)
cover JVM/native evaluation, optimized cel-java, prepared-input controls, ingestion
allocation, and the separate compilation/image-AST comparison. Raw observations,
source/runtime/artifact identities, observed ranges and remaining memory gaps are
preserved. Timing wins do not establish universal optimality or smaller process RSS.

All 75 qualification targets pass, including conformance, packaged consumers,
allocation and native guest-JIT gates. Exact-version staging passes for all four
modules. Full-source coverage meets the unchanged 99.8% line/branch floors, and
CodSpeed classifies all 21 cases as unchanged against pre-adoption main.

## [0.9.0](https://github.com/elide-dev/trufflecel/compare/v0.8.0...v0.9.0) (2026-11-08)


### ⚠ BREAKING CHANGES

* CelException no longer extends IllegalArgumentException; callers that caught IllegalArgumentException to observe CEL failures must catch CelException (or RuntimeException).

### Features

* integrate CEL parity and TruffleData 0.9.0 ([d0ef064](https://github.com/elide-dev/trufflecel/commit/d0ef064663b6a30b52054bcca6ef332e84ada741))


### Performance Improvements

* keep compiled error paths compiled ([#46](https://github.com/elide-dev/trufflecel/issues/46)) ([41f889b](https://github.com/elide-dev/trufflecel/commit/41f889b94f10735674d34aeed7c968edaa7abebf))

## [0.8.0](https://github.com/elide-dev/trufflecel/compare/v0.7.0...v0.8.0) (2026-11-07)


### Build System

* upgrade TruffleData to 0.8.0 and refresh dependencies ([#21](https://github.com/elide-dev/trufflecel/issues/21)) ([0cf2b4d](https://github.com/elide-dev/trufflecel/commit/0cf2b4d46ab817c423008d30aa4b8e62ea97d6f0))

## [0.7.0](https://github.com/elide-dev/trufflecel/compare/v0.4.1...v0.7.0) (2026-11-06)


### ⚠ BREAKING CHANGES

* Ordinary `Program.evaluate(Map)` / `test(Map)` now borrow inputs. Callers must keep
  bindings and reachable data stable until evaluation returns, including during callbacks.
  Normalization and bounds checks happen when a binding is read; unused bindings are no
  longer eagerly traversed or rejected. Use `Activation.snapshot` for eager validation
  and isolation. See [the input contract](docs/INTEGRATION.md#borrowed-input-bindings).

### Features

* add reusable activation snapshots with independent evaluation state ([9e28a45](https://github.com/elide-dev/trufflecel/commit/9e28a45b3f7f788f796d12f61bbe5e54d8f3ac8a))
* prepare protobuf evaluation and borrow stable inputs ([#16](https://github.com/elide-dev/trufflecel/issues/16)) ([995c9cb](https://github.com/elide-dev/trufflecel/commit/995c9cb10b15b222795c2babf1320e50802d69e9))


### Bug Fixes

* recognize all numeric wrappers in standard Any payloads ([4fe7b23](https://github.com/elide-dev/trufflecel/commit/4fe7b23c89c39807b2351ba8c586883b9e9b7829))
* validate production protobuf against the complete CEL corpus ([0746920](https://github.com/elide-dev/trufflecel/commit/07469207f895d7e41971cd41a2aaabbb12e80e54))


### Performance Improvements

* add representative CEL comparisons and cold evaluation curves ([b707757](https://github.com/elide-dev/trufflecel/commit/b707757a2901bd45bdf122592ca369bd8efcc7f6))
* borrow stable input bindings during evaluation ([4b24ef8](https://github.com/elide-dev/trufflecel/commit/4b24ef8883c71e7754c1ddce736f0acea614a8ac))
* bound native comparison heaps and retain warmup follow-ups ([d4f96c3](https://github.com/elide-dev/trufflecel/commit/d4f96c3685cddf6deeb5229a1bb7d1f906a811de))
* expand opt-in activation benchmarks to all representative workloads ([e457bf0](https://github.com/elide-dev/trufflecel/commit/e457bf087a5f2e463368368401f1d668bcea2e4e))
* prepare nested protobuf and well-known field access ([c669099](https://github.com/elide-dev/trufflecel/commit/c6690994d7583eff6b98cd8bed7d79fd47143d06))
* prepare protobuf scalar reads and own collection storage ([5dd051f](https://github.com/elide-dev/trufflecel/commit/5dd051f9bbe071ff88a6b92b3b1b5a1286e7198b))
* retain process ranges and validate complete measurement matrices ([aa3b5eb](https://github.com/elide-dev/trufflecel/commit/aa3b5ebe0ae4cb85e85b85d454e8f1ef25589526))
* reuse exported protobuf messages during CEL equality ([943b7c5](https://github.com/elide-dev/trufflecel/commit/943b7c573b8898871100177c37862007bf634758))


### Build System

* upgrade TruffleData to 0.7.0 ([c4f5665](https://github.com/elide-dev/trufflecel/commit/c4f5665892f1c941f88b16cce4c73e7fdc0b91e5))

## [0.4.1](https://github.com/elide-dev/trufflecel/compare/v0.4.0...v0.4.1) (2026-11-05)


### Bug Fixes

* isolate source lookup and upgrade TruffleData to 0.6.0 ([#14](https://github.com/elide-dev/trufflecel/issues/14)) ([cbfbb22](https://github.com/elide-dev/trufflecel/commit/cbfbb22254bee5eba1844af527a342eb34074e23))

## [0.4.0](https://github.com/elide-dev/trufflecel/compare/v0.3.0...v0.4.0) (2026-11-04)


### Features

* complete supported README capabilities ([#12](https://github.com/elide-dev/trufflecel/issues/12)) ([224d464](https://github.com/elide-dev/trufflecel/commit/224d4643222cfcad8a94e0155e86a3987a06d248))
* dual-license TruffleCEL and establish community policies ([e508358](https://github.com/elide-dev/trufflecel/commit/e50835802bb3ee7d30e46a98eb58d1ad02fe8811))
* support the complete CEL conformance corpus with TruffleData 0.4.0 ([9b423d3](https://github.com/elide-dev/trufflecel/commit/9b423d3c30ea8b673397f61032b711f5c153e24a))


### Bug Fixes

* align Go SDK with updated Gazelle dependencies ([334f2c6](https://github.com/elide-dev/trufflecel/commit/334f2c61b1feedcf960dcecfdac4d44c403539a6))

## [0.3.0](https://github.com/elide-dev/trufflecel/compare/v0.2.0...v0.3.0) (2026-11-04)


### Features

* adopt TruffleData 0.3.0 and GraalVM .24 ([dde52b4](https://github.com/elide-dev/trufflecel/commit/dde52b44e68b0aead8cc530410ccc4aa0e349ed0))

## [0.2.0](https://github.com/elide-dev/trufflecel/compare/v0.1.0...v0.2.0) (2026-11-04)


### Features

* **benchmarks:** compare allocation costs and fixed-work peak RSS ([a44e273](https://github.com/elide-dev/trufflecel/commit/a44e273857efd3c4437ea04389650dfa28e483a5))
* **benchmarks:** measure interpreter execution and per-process peak RSS ([ad3fdcb](https://github.com/elide-dev/trufflecel/commit/ad3fdcbe6366425ff61dfe070754bf65340654dd))
* compare CEL compilation and evaluation on JVM and Native Image ([c4f0f20](https://github.com/elide-dev/trufflecel/commit/c4f0f203d295ba2975b61a14df89decef3810cfa))
* expose Truffle instrumentation and publish memory benchmarks ([76f2851](https://github.com/elide-dev/trufflecel/commit/76f28514d87494cedd10d95fa73f6fe8eed2418d))


### Bug Fixes

* **benchmarks:** exclude environment setup from image frontend timings ([f243780](https://github.com/elide-dev/trufflecel/commit/f2437800a29dd618d8b9cc597c8305d8989dd8ba))
* **benchmarks:** initialize upstream constants for image-build ASTs ([e3df286](https://github.com/elide-dev/trufflecel/commit/e3df286ada04fe052f5ab2d6e732b0ee893bd732))
* **benchmarks:** materialize runfiles for local timing after RBE builds ([64abff6](https://github.com/elide-dev/trufflecel/commit/64abff68e40a56993266af1c555c0a2e6e3e6f19))
* **release:** keep Bazel module version synchronized ([d3a0c42](https://github.com/elide-dev/trufflecel/commit/d3a0c42bbb5954b32ab74905e89cddd47c92fd8e))
* **release:** keep Maven versions out of Bazel dependency resolution ([aa7eab5](https://github.com/elide-dev/trufflecel/commit/aa7eab5801616515d79d3ec57a11c333728c11f2))


### Performance Improvements

* allocate only the collections each comprehension needs ([456e1bc](https://github.com/elide-dev/trufflecel/commit/456e1bcd67d821a192c6e4db9857672f562cd0dc))
* avoid argument arrays for string predicates ([5bdd9be](https://github.com/elide-dev/trufflecel/commit/5bdd9be291d45cc606b94e8b353cd52c6a55139d))
* bound compilation work for scoped evaluations ([325e7cb](https://github.com/elide-dev/trufflecel/commit/325e7cbf6fb8f76c36228088b2b46907c820adfe))
* count comprehension results without retaining lists ([63e1139](https://github.com/elide-dev/trufflecel/commit/63e1139173f3a8d52f20c770b6f43f165e17b772))
* eliminate eligible comprehension scope allocations ([83d8ffc](https://github.com/elide-dev/trufflecel/commit/83d8ffc85a5a49261d884c05202def0408c8e109))
* let guest compilation eliminate evaluation contexts ([78a4c2c](https://github.com/elide-dev/trufflecel/commit/78a4c2c7bcc08e7031dcfd8f3679dffc1036afda))
* lower constant-right integer arithmetic chains ([a44e445](https://github.com/elide-dev/trufflecel/commit/a44e445372367a8d701196dc083294f099e2521b))
* reduce integer operator and input normalization allocations ([300a638](https://github.com/elide-dev/trufflecel/commit/300a63870744e4b4022d5afaf93e33af2577cddb))
* reduce scalar interpreter dispatch and activation allocations ([94f39d7](https://github.com/elide-dev/trufflecel/commit/94f39d7ab00b9972a899085bf234e2c8b369a367))
* resolve local reads to lexical scope slots ([252466e](https://github.com/elide-dev/trufflecel/commit/252466ee59d82ae0a8eb445240ad474ebd94a9a3))
* reuse immutable compiler declarations ([385d755](https://github.com/elide-dev/trufflecel/commit/385d755a5b8c96b85d2378145aeb49d185422fe4))
* reuse immutable scalar binding snapshots ([d415645](https://github.com/elide-dev/trufflecel/commit/d415645e4e4b699dc8650f45db2bde9bbd144eb8))
* reuse lexer operator spellings ([ede695a](https://github.com/elide-dev/trufflecel/commit/ede695a90b28fa454cf76450f0e60a3b6119f8b4))
* reuse owned snapshots for comprehension iteration ([75d0941](https://github.com/elide-dev/trufflecel/commit/75d09415ba2bc3c9b17cf133747cafba437ebe77))
* **runtime:** avoid map iteration during object type dispatch ([4e9d35a](https://github.com/elide-dev/trufflecel/commit/4e9d35ae1bcf5d6185e582979d734a94ff19dfb7))
* **runtime:** compact small activations and reuse default compiler environment ([c7b6b6a](https://github.com/elide-dev/trufflecel/commit/c7b6b6a814aa4ae6ab5643f4c59c4422287836af))
* **runtime:** reduce field dispatch and numeric equality overhead ([cd3befb](https://github.com/elide-dev/trufflecel/commit/cd3befb985e6ebef4d9b1081cd0f7751d4f395cd))
* **runtime:** reuse local binding slots and defer scope allocation ([b489810](https://github.com/elide-dev/trufflecel/commit/b489810b0f17cbf79688674a87a3b91761e4b474))
* skip constructor-only adapters during runtime dispatch ([b4a0150](https://github.com/elide-dev/trufflecel/commit/b4a0150eb79126fd211c6a97ce33870093ea2389))
* use checked identifiers for single-binding lookup ([65c9089](https://github.com/elide-dev/trufflecel/commit/65c9089d0667b032c19443e03f90327bbac11b3e))
* validate small scalar activations without iterators ([04d83d6](https://github.com/elide-dev/trufflecel/commit/04d83d6c7f5e1a75636d5ad30e5d98e240c35568))

## [0.1.0](https://github.com/elide-dev/trufflecel/compare/v0.1.0-alpha.2...v0.1.0) (2026-11-03)


### Features

* adopt TruffleData 0.1.0 native protobuf rows and codec ([5e053f5](https://github.com/elide-dev/trufflecel/commit/5e053f538156e4c9a03a378fa51ce19e8a89f85f))


### Bug Fixes

* **deps:** align GraalVM toolchains and libraries with elide.23 ([a42b848](https://github.com/elide-dev/trufflecel/commit/a42b84854ab991abfd8042cde791969bbc93868e))

## [0.1.0-alpha.2](https://github.com/elide-dev/trufflecel/compare/v0.1.0-alpha.1...v0.1.0-alpha.2) (2026-11-03)


### Bug Fixes

* enforce guest JIT compilation and allocation gates ([eeb1876](https://github.com/elide-dev/trufflecel/commit/eeb18768249abc92fdf245e457bcaec9b4fb1699))

## [0.1.0-alpha.1](https://github.com/elide-dev/trufflecel/compare/v0.1.0-alpha.0...v0.1.0-alpha.1) (2026-11-03)


### Features

* implement optional values and CEL comprehension and library extensions ([0c7221b](https://github.com/elide-dev/trufflecel/commit/0c7221b98aaf80695dbb549d355df9bfba08187b))
* introduce TruffleCEL with Bazel CI and native benchmarks ([6d38bcb](https://github.com/elide-dev/trufflecel/commit/6d38bcbadf9acd89321c1908b9b66c2195f44c64))


### Bug Fixes

* adopt TruffleData alpha.3 and align protobuf publication dependencies ([feae81a](https://github.com/elide-dev/trufflecel/commit/feae81a44e9fdd91220c39b690f47dcda4a6d699))
* **ci:** use built-in token for Release Please and dispatch release checks ([0d3cbb2](https://github.com/elide-dev/trufflecel/commit/0d3cbb284d81fd8a1c3a6b6c8ecdfc7eb217967f))
* **deps:** upgrade TruffleData to 0.1.0-alpha.4 ([ea7252b](https://github.com/elide-dev/trufflecel/commit/ea7252b0c54868e1bf5c5b9ba8059df63560d3f7))


### Performance Improvements

* resolve extension dispatch while compiling CEL expressions ([18e5d7b](https://github.com/elide-dev/trufflecel/commit/18e5d7b9ace103460109a7f6718ae57452c9f21c))

## Changelog

Release Please maintains this file from conventional commits. No TruffleCEL release has
been published by this repository setup.
