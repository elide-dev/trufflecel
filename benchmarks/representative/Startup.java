package dev.trufflecel;

import static java.util.Objects.requireNonNull;

import com.google.gson.Gson;
import com.google.protobuf.Message;
import com.oracle.truffle.runtime.OptimizedCallTarget;
import dev.cel.common.CelAbstractSyntaxTree;
import dev.trufflecel.bench.proto.PolicySchema.Request;
import java.util.*;
import org.graalvm.nativeimage.ImageInfo;

/** External timing ends at the flushed readiness marker, before reporting and context teardown. */
public final class Startup {
  private static final String READY = "TRUFFLECEL_STARTUP_READY";

  public static void main(String[] args) throws Exception {
    if (args.length == 1 && args[0].equals("control")) {
      System.out.println(READY);
      System.out.flush();
      System.out.println("{\"control\":true,\"verified\":true}");
      return;
    }
    if (args.length != 4 && args.length != 5)
      throw new IllegalArgumentException(
          "engine workload runtime|image input-index [context|direct]");
    long start = System.nanoTime();
    String engine = args[0], workload = args[1], mode = args[2];
    if (!Set.of("truffle-interpreter", "truffle-jit", "cel-java-optimized").contains(engine)
        || !Set.of("runtime", "image").contains(mode)) throw new IllegalArgumentException();
    boolean ours = engine.startsWith("truffle-"), image = mode.equals("image");
    String embedding = args.length == 5 ? args[4] : "context";
    if (!Set.of("context", "direct").contains(embedding))
      throw new IllegalArgumentException("embedding");
    // Plain Java programs need a context only for TruffleRegex acceleration. Keep that
    // backend in both controls; do not make a startup win by substituting RE2/J.
    boolean enterContext = embedding.equals("context") || workload.equals("map-regex");
    if (ours && !enterContext) {
      // These fresh-process controls must configure the standalone engine before its
      // first call target. Never change process-global options in the library itself.
      System.setProperty(
          "polyglot.engine.Compilation", Boolean.toString(engine.equals("truffle-jit")));
      System.setProperty("polyglot.engine.BackgroundCompilation", "false");
      System.setProperty("polyglot.engine.CompilationFailureAction", "Throw");
      System.setProperty("polyglot.compiler.TreatPerformanceWarningsAsErrors", "all");
      System.setProperty("polyglot.compiler.MaximumGraalGraphSize", "10000");
    }
    int inputIndex = Integer.parseInt(args[3]);
    if (inputIndex < 0 || inputIndex > 3) throw new IllegalArgumentException("input-index");
    if (ImageInfo.inImageRuntimeCode() && image != StartupImageMode.PREPARED)
      throw new IllegalArgumentException("Wrong native artifact for preparation mode");
    if (image && (!ImageInfo.inImageRuntimeCode() || !StartupPrepared.BUILT_IN_IMAGE))
      throw new IllegalArgumentException("Image preparation requires Native Image");
    String source = Workloads.source(workload);
    var input = new LinkedHashMap<>(Workloads.Raw.INPUTS.get(inputIndex));
    byte[] wire = ((Message) requireNonNull(input.get("request"))).toByteArray();
    Object expected = Workloads.expected(workload, inputIndex);
    long fixture = System.nanoTime();
    ProtobufType adapter =
        ours ? (image ? StartupPrepared.ADAPTER : new ProtobufType(Request.getDescriptor())) : null;
    long adapted = System.nanoTime();
    input.put(
        "request",
        ours ? requireNonNull(adapter).decode(new Bytes(wire)) : Request.parseFrom(wire));
    Map<String, Object> bindings = workload.equals("scalar") ? Map.of("x", input.get("x")) : input;
    long decoded = System.nanoTime();
    try (var e = new Engines(engine, enterContext, image, adapter)) {
      long configured = System.nanoTime();
      Object ast =
          image
              ? requireNonNull(StartupPrepared.AST.get(engine))[
                  Arrays.asList(Workloads.NAMES).indexOf(workload)]
              : e.prepare(source);
      long prepared = System.nanoTime();
      Engines.Evaluation evaluation;
      if (ours) {
        e.truffle = ((PreparedProgram) ast).instantiate();
        evaluation = i -> requireNonNull(e.truffle).evaluate(bindings);
      } else {
        var program = requireNonNull(e.runtime).createProgram((CelAbstractSyntaxTree) ast);
        evaluation = i -> program.eval(bindings);
      }
      long planned = System.nanoTime();
      Object result = evaluation.run(inputIndex);
      if (!expected.equals(result)) throw new AssertionError("Wrong startup result: " + workload);
      e.verifyTier(false);
      boolean compiled =
          e.truffle != null
              && requireNonNull(e.truffle).callTarget() instanceof OptimizedCallTarget t
              && t.isValidLastTier();
      long verified = System.nanoTime();
      System.out.println(READY);
      System.out.flush();
      var out = new LinkedHashMap<String, Object>();
      out.put("control", false);
      out.put("verified", true);
      out.put("runtime", ImageInfo.inImageRuntimeCode() ? "svm" : "jvm");
      out.put("engine", engine);
      out.put("workload", workload);
      out.put("mode", mode);
      out.put("input_index", inputIndex);
      out.put("embedding", embedding);
      out.put("context_created", e.context != null);
      out.put("image_prepared", image);
      out.put("guest_compiled_at_first_result", compiled);
      out.put("fixture_and_wire_ns", fixture - start);
      out.put("adapter_ns", adapted - fixture);
      out.put("decode_ns", decoded - adapted);
      out.put("configure_ns", configured - decoded);
      out.put("prepare_ns", prepared - configured);
      out.put("plan_ns", planned - prepared);
      out.put("evaluate_and_verify_ns", verified - planned);
      out.put("main_to_verified_ns", verified - start);
      System.out.println(new Gson().toJson(out));
    }
  }
}
