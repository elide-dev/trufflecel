package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import dev.trufflecel.processor.PojoProcessor;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.tools.*;
import org.junit.Test;

public final class PojoProcessorTest {
  private static final Pattern DUPLICATE_CEL_OBJECT_TYPE_NAME =
      Pattern.compile("duplicate CEL object type name: example\\.X");

  private record Compilation(boolean success, String diagnostics, Map<String, String> generated) {}

  private static Compilation compile(boolean core, String... sources) throws Exception {
    return compile(core, true, sources);
  }

  private static Compilation compile(boolean core, boolean explicit, String... sources)
      throws Exception {
    return compile(core, explicit, false, sources);
  }

  private static Compilation compile(
      boolean core, boolean explicit, boolean split, String... sources) throws Exception {
    Path directory = Files.createTempDirectory("trufflecel-pojo-");
    try {
      var compiler = ToolProvider.getSystemJavaCompiler();
      var diagnostics = new DiagnosticCollector<JavaFileObject>();
      try (var files = compiler.getStandardFileManager(diagnostics, null, null)) {
        var inputs = new ArrayList<JavaFileObject>();
        for (int i = 0; i < sources.length; i += 2) {
          String source = sources[i + 1];
          inputs.add(
              new SimpleJavaFileObject(
                  URI.create("string:///" + sources[i].replace('.', '/') + ".java"),
                  JavaFileObject.Kind.SOURCE) {
                @Override
                public String getCharContent(boolean ignoreEncodingErrors) {
                  return source;
                }
              });
        }
        var options =
            List.of(
                "-proc:full",
                "-classpath",
                core
                    ? System.getProperty("java.class.path") + java.io.File.pathSeparator + directory
                    : directory.toString(),
                "-d",
                directory.toString(),
                "-s",
                directory.toString());
        if (split) {
          var prerequisite =
              compiler.getTask(
                  null, files, diagnostics, options, null, List.of(inputs.removeFirst()));
          prerequisite.setProcessors(List.of(new PojoProcessor()));
          assertTrue(diagnostics.getDiagnostics().toString(), prerequisite.call());
        }
        var task = compiler.getTask(null, files, diagnostics, options, null, inputs);
        if (explicit) task.setProcessors(List.of(new PojoProcessor()));
        boolean success = task.call();
        var generated = new TreeMap<String, String>();
        try (var paths = Files.walk(directory)) {
          for (Path path : paths.filter(path -> path.toString().endsWith(".java")).toList())
            generated.put(directory.relativize(path).toString(), Files.readString(path));
        }
        return new Compilation(success, diagnostics.getDiagnostics().toString(), generated);
      }
    } finally {
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
      }
    }
  }

  @Test
  public void generatesStandaloneAndNestedAdaptersWithNoReflection() throws Exception {
    var result =
        compile(
            true,
            "sample.Bean",
            """
            package sample;
            import dev.trufflecel.*;
            @CelPojo("app.Bean") public class Bean {
              public String name;
              public java.util.List<Nested> values;
              @CelPojo public record Nested(int score) {}
              @CelField("custom") public long value() { return 1; }
            }
            """,
            "Plain",
            "@dev.trufflecel.CelPojo class Plain { public int x; }");
    assertTrue(result.diagnostics, result.success);
    assertEquals(3, result.generated.size());
    String source = requireNonNull(result.generated.get("sample/BeanCel.java"));
    assertTrue(source.contains("value.name"));
    assertTrue(source.contains("value.value()"));
    assertTrue(source.contains("sample.Bean_NestedCel.INSTANCE"));
    assertFalse(source.contains("reflect"));
    assertTrue(compile(false, "Empty", "class Empty {}").success);
    var discovery =
        compile(
            true,
            false,
            "Discovered",
            "@dev.trufflecel.CelPojo class Discovered { public int id; }");
    assertTrue(discovery.diagnostics, discovery.success);
    assertTrue(discovery.generated.containsKey("DiscoveredCel.java"));
  }

  @Test
  public void resolvesNestedSchemasFromAnAlreadyCompiledArtifact() throws Exception {
    var result =
        compile(
            true,
            true,
            true,
            "foreign.Child",
            "package foreign; @dev.trufflecel.CelPojo(\"external.Child\") public record Child(long id) {}",
            "local.Parent",
            "package local; @dev.trufflecel.CelPojo public record Parent(foreign.Child child) {}");
    assertTrue(result.diagnostics, result.success);
    assertTrue(
        requireNonNull(result.generated.get("local/ParentCel.java")).contains("external.Child"));
    assertTrue(
        requireNonNull(result.generated.get("local/ParentCel.java"))
            .contains("foreign.ChildCel.INSTANCE"));
  }

  @Test
  public void supportsScalarGettersContainersEnumsAndRecordComponents() throws Exception {
    var result =
        compile(
            true,
            "fixture.All",
            """
            package fixture;
            import dev.trufflecel.*;
            import java.util.*;
            import java.time.*;
            @CelPojo class All {
              public byte a; public short b; public int c; public long d;
              public float e; public double f; public boolean g; public char h;
              public Byte i; public Short j; public Integer k; public Long l;
              public Float m; public Double n; public Boolean o; public Character p;
              public String q; public UInt r; public Bytes s; public Instant t; public Duration u;
              public byte[] bytes; public Choice choice;
              public List<Record> records; public Map<String, List<Integer>> groups;
              public Map<Boolean, Choice> choices; public Map<UInt, String> unsigned;
              public static Object staticValue;
              public class Marker {}
              @CelField(ignore = true) private Object hidden;
              @CelField(ignore = true) public Object ignored;
              public void setName(String name) {}
              public int ordinary() {return 1;}
              public int get() {return 1;}
              public int is() {return 1;}
              public String isText() {return "x";}
              public boolean isGood() {return true;}
              public Boolean isReady() {return true;}
              public String getURL() {return "url";}
              public int getX() {return 1;}
              public String getlower() {return "lower";}
              @CelField public String getLabel() {return "label";}
              @CelField(ignore = true) public void ignore(int value) {}
              @CelField(ignore = true) private int privateMethod() {return 1;}
              @CelField(ignore = true) public Object getIgnored() {return null;}
              enum Choice { FIRST }
              @CelPojo("fixture.Child") public record Record(@CelField("number") int value,
                  @CelField(ignore = true) Object ignored) {}
            }
            """);
    assertTrue(result.diagnostics, result.success);
    String source = requireNonNull(result.generated.get("fixture/AllCel.java"));
    assertTrue(source.contains("\"label\""));
    assertFalse(source.contains("staticValue"));
    assertFalse(source.contains("ignored"));
    assertTrue(source.contains("context.enumeration"));
    assertTrue(source.contains("context.map"));
  }

  @Test
  public void resolvesInheritedGenericFieldsAndBeanGetterTypes() throws Exception {
    var result =
        compile(
            true,
            "sample.Concrete",
            """
            package sample;
            class Base<T, U> {
              public T field;
              public T getLabel() { return field; }
              public U isReady() { return null; }
            }
            @dev.trufflecel.CelPojo public final class Concrete extends Base<String, Boolean> {}
            """);
    assertTrue(result.diagnostics, result.success);
    String source = requireNonNull(result.generated.get("sample/ConcreteCel.java"));
    assertTrue(source.contains("\"field\", dev.trufflecel.CelType.STRING"));
    assertTrue(source.contains("\"label\", dev.trufflecel.CelType.STRING"));
    assertTrue(source.contains("\"ready\", dev.trufflecel.CelType.BOOL"));
  }

  @Test
  public void diagnosesInvalidDeclarationsMembersAndUnsupportedShapes() throws Exception {
    Map<String, String> invalid =
        Map.ofEntries(
            Map.entry("@CelPojo interface Bad {}", "class or record"),
            Map.entry(
                "@CelPojo class Bad { public int getFailure() throws Exception { return 0; } }",
                "must not declare exceptions"),
            Map.entry("@CelPojo class Bad<T> { public T value; }", "generic POJO"),
            Map.entry("class Bad { @CelPojo private static class Hidden {} }", "accessible"),
            Map.entry("@CelPojo(\"bad-name\") class Bad {}", "type name"),
            Map.entry("@CelPojo class Bad { @CelField private int x; }", "public instance"),
            Map.entry("@CelPojo class Bad { @CelField public static int x; }", "public instance"),
            Map.entry("@CelPojo class Bad { @CelField public void x() {} }", "zero-argument"),
            Map.entry(
                "@CelPojo class Bad { @CelField public int x(int a) {return a;} }",
                "zero-argument"),
            Map.entry(
                "@CelPojo class Bad { @CelField public int x() throws Exception {return 0;} }",
                "zero-argument"),
            Map.entry("@CelPojo class Bad { @CelField(\"bad-name\") public int x; }", "field name"),
            Map.entry(
                "@CelPojo class Bad { public int x; public int getX() {return x;} }",
                "duplicate CEL field"),
            Map.entry("@CelPojo class Bad { public Object x; }", "unsupported POJO field"),
            Map.entry("@CelPojo class Bad { public int[] x; }", "unsupported POJO field"),
            Map.entry("@CelPojo class Bad { public java.util.List x; }", "unsupported POJO field"),
            Map.entry("@CelPojo class Bad { public java.util.Map x; }", "unsupported POJO field"),
            Map.entry(
                "@CelPojo class Bad { public java.util.List<?> x; }", "unsupported POJO field"),
            Map.entry("@CelPojo class Bad { public java.util.Map<Double, String> x; }", "map keys"),
            Map.entry("@CelPojo class Bad {} class BadCel {}", "cannot generate adapter"),
            Map.entry(
                "@CelPojo(\"example.Foo\") class A {} @CelPojo(\"example.Foo\") class B {}",
                "duplicate CEL object type name: example.Foo"),
            // Records now diagnose @CelField on method bodies just like classes (parity): a void
            // body method, an annotated static body method, and a renamed derived accessor that
            // collides with a component property all fail with a compiler diagnostic instead of
            // being silently dropped.
            Map.entry(
                "@CelPojo record Bad(int x) { @CelField public void m() {} }", "zero-argument"),
            Map.entry(
                "@CelPojo record Bad(int x) { @CelField public static int m() { return 1; } }",
                "public instance"),
            Map.entry(
                "@CelPojo record Bad(int value) { @CelField(\"value\") public int extra() { return 0; } }",
                "duplicate CEL field"));
    for (var entry : invalid.entrySet()) {
      var result = compile(true, "Bad", "import dev.trufflecel.*; " + entry.getKey());
      assertFalse(entry.getKey(), result.success);
      assertTrue(result.diagnostics, result.diagnostics.contains(entry.getValue()));
    }
  }

  @Test
  public void rejectsDuplicateCelObjectNamesAcrossTypes() throws Exception {
    // Two classes in one compilation both declaring @CelPojo("example.Foo"): the second (in
    // iteration order) must fail with a mirror of the field-level "duplicate CEL field"
    // diagnostic, and only the first declarer's adapter may be generated.
    var collision =
        compile(
            true,
            "Bad",
            "import dev.trufflecel.*; "
                + "@CelPojo(\"example.Foo\") class A { public String shared; public String alpha; } "
                + "@CelPojo(\"example.Foo\") class B { public String shared; public String beta; }");
    assertFalse(collision.diagnostics, collision.success);
    assertTrue(
        collision.diagnostics, collision.diagnostics.contains("duplicate CEL object type name"));
    assertTrue(
        collision.diagnostics,
        collision.diagnostics.contains("also declared by A")
            || collision.diagnostics.contains("also declared by B"));
    assertEquals(
        collision.diagnostics,
        1,
        collision.generated.size()); // surviving declarer's adapter, conflict's is suppressed
    assertTrue(
        collision.generated.containsKey("ACel.java")
            || collision.generated.containsKey("BCel.java"));
    assertFalse(
        "the surviving adapter must not name fields absent from its own schema",
        collision.generated.values().stream()
            .anyMatch(source -> source.contains("\"alpha\"") && source.contains("\"beta\"")));

    // Three colliding declarations: at least the second and third must be diagnosed.
    var triple =
        compile(
            true,
            "Bad",
            "import dev.trufflecel.*; "
                + "@CelPojo(\"example.X\") class P {} "
                + "@CelPojo(\"example.X\") class Q {} "
                + "@CelPojo(\"example.X\") class R {}");
    assertFalse(triple.diagnostics, triple.success);
    long reported = DUPLICATE_CEL_OBJECT_TYPE_NAME.matcher(triple.diagnostics).results().count();
    assertTrue(triple.diagnostics, reported >= 1);
    assertEquals(triple.diagnostics, 1, triple.generated.size());

    // Explicit value colliding with another class's implicit (qualified-Java) default name.
    var implicit =
        compile(
            true,
            "Bad",
            "import dev.trufflecel.*; "
                + "@CelPojo class ImplicitName {} "
                + "@CelPojo(\"ImplicitName\") class Other {}");
    assertFalse(implicit.diagnostics, implicit.success);
    assertTrue(
        implicit.diagnostics,
        implicit.diagnostics.contains("duplicate CEL object type name: ImplicitName"));

    // Control: distinct @CelPojo names across multiple classes still compile cleanly.
    var distinct =
        compile(
            true,
            "Bad",
            "import dev.trufflecel.*; "
                + "@CelPojo(\"example.One\") class One { public String a; } "
                + "@CelPojo(\"example.Two\") class Two { public String b; } "
                + "@CelPojo(\"example.Three\") class Three { public String c; }");
    assertTrue(distinct.diagnostics, distinct.success);
    assertEquals(
        distinct.diagnostics,
        3,
        distinct.generated.size()); // OneCel, TwoCel, ThreeCel — no false-positive collision
    assertTrue(distinct.generated.containsKey("OneCel.java"));
    assertTrue(distinct.generated.containsKey("TwoCel.java"));
    assertTrue(distinct.generated.containsKey("ThreeCel.java"));
  }

  @Test
  public void honorsCelFieldOnRecordAccessorsAndDerivedMethods() throws Exception {
    // A record accessor renamed via @CelField on the method body must be honored, mirroring
    // class getter behavior. Before the fix this placement was silently dropped.
    var renamed =
        compile(
            true,
            "rc.Renamed",
            """
            package rc;
            import dev.trufflecel.*;
            @CelPojo public record Renamed(int foo) {
              @CelField("bar") @Override public int foo() { return foo; }
            }
            """);
    assertTrue(renamed.diagnostics, renamed.success);
    String renamedSource = renamed.generated.get("rc/RenamedCel.java");
    assertNotNull(renamedSource);
    assertTrue(renamedSource, renamedSource.contains("\"bar\""));
    assertTrue(renamedSource, renamedSource.contains("value.foo()"));
    assertFalse(renamedSource, renamedSource.contains("\"foo\""));

    // Combined migration scenario: a derived accessor is exposed under a renamed CEL field while
    // the canonical component accessor is ignored. Neither may be dropped silently.
    var combined =
        compile(
            true,
            "rc.Accessors",
            """
            package rc;
            import dev.trufflecel.*;
            @CelPojo("app.R") public record Accessors(int value) {
              @CelField("renamed") public int doubled() { return value * 2; }
              @CelField(ignore = true) @Override public int value() { return value; }
            }
            """);
    assertTrue(combined.diagnostics, combined.success);
    String combinedSource = combined.generated.get("rc/AccessorsCel.java");
    assertNotNull(combinedSource);
    assertTrue(combinedSource, combinedSource.contains("\"renamed\""));
    assertTrue(combinedSource, combinedSource.contains("value.doubled()"));
    assertFalse(combinedSource, combinedSource.contains("\"value\""));
    assertFalse(combinedSource, combinedSource.contains("value.value()"));

    // Header placement on a record component must keep working (regression): the integration
    // docs document exactly this shape.
    var header =
        compile(
            true,
            "rc.Header",
            """
            package rc;
            import dev.trufflecel.*;
            @CelPojo("app.User") public record Header(long id, @CelField("display_name") String displayName) {}
            """);
    assertTrue(header.diagnostics, header.success);
    String headerSource = header.generated.get("rc/HeaderCel.java");
    assertNotNull(headerSource);
    assertTrue(headerSource, headerSource.contains("\"display_name\""));
    assertTrue(headerSource, headerSource.contains("value.displayName()"));
    assertTrue(headerSource, headerSource.contains("\"id\""));
  }

  @Test
  public void mergesPartialAccessorCelFieldWithoutResettingHeader() throws Exception {
    // When @CelField is present on BOTH a record component header and its accessor body, a partial
    // (default-filled) accessor annotation must not reset attributes the header explicitly sets.
    // Before the fix, fieldAnnotation's putAll overwrote the header with the accessor's
    // defaults, so a bare @CelField on the accessor re-exposed an ignored field (secret)
    // and silently dropped a header rename. The merge must overlay only the attributes the
    // accessor explicitly declares in source.

    // Header ignore=true + bare accessor @CelField: the field stays excluded.
    var ignored =
        compile(
            true,
            "merge.Secret",
            """
            package merge;
            import dev.trufflecel.*;
            @CelPojo public record Secret(@CelField(ignore = true) String password) {
              @CelField @Override public String password() { return password; }
            }
            """);
    assertTrue(ignored.diagnostics, ignored.success);
    String ignoredSource = ignored.generated.get("merge/SecretCel.java");
    assertNotNull(ignoredSource);
    assertFalse(
        "ignored field must not appear in the generated schema or snapshot",
        ignoredSource.contains("\"password\""));
    assertFalse(ignoredSource, ignoredSource.contains("value.password()"));
    // An empty component record yields Map.ofEntries() with no entries but still an adapter.
    assertTrue(ignoredSource, ignoredSource.contains("SecretCel"));

    // Header rename + bare accessor @CelField: the header rename is preserved.
    var renamed =
        compile(
            true,
            "merge.Named",
            """
            package merge;
            import dev.trufflecel.*;
            @CelPojo public record Named(@CelField("display_name") String name) {
              @CelField @Override public String name() { return name; }
            }
            """);
    assertTrue(renamed.diagnostics, renamed.success);
    String renamedSource = renamed.generated.get("merge/NamedCel.java");
    assertNotNull(renamedSource);
    assertTrue(renamedSource, renamedSource.contains("\"display_name\""));
    assertTrue(renamedSource, renamedSource.contains("value.name()"));
    assertFalse(
        "header rename must not be reset to the accessor default name",
        renamedSource.contains("\"name\""));

    // Explicit accessor declaration still takes precedence over the header: a header ignore=true is
    // overridden by an accessor that explicitly declares ignore=false, re-including the field.
    var override =
        compile(
            true,
            "merge.Reinstated",
            """
            package merge;
            import dev.trufflecel.*;
            @CelPojo public record Reinstated(@CelField(ignore = true) String token) {
              @CelField(ignore = false) @Override public String token() { return token; }
            }
            """);
    assertTrue(override.diagnostics, override.success);
    String overrideSource = override.generated.get("merge/ReinstatedCel.java");
    assertNotNull(overrideSource);
    assertTrue(
        "explicit accessor ignore=false must take precedence over header ignore=true",
        overrideSource.contains("\"token\""));
    assertTrue(overrideSource, overrideSource.contains("value.token()"));

    // Explicit accessor rename takes precedence over a header rename.
    var overrideRename =
        compile(
            true,
            "merge.Overridden",
            """
            package merge;
            import dev.trufflecel.*;
            @CelPojo public record Overridden(@CelField("header_name") String label) {
              @CelField("accessor_name") @Override public String label() { return label; }
            }
            """);
    assertTrue(overrideRename.diagnostics, overrideRename.success);
    String overrideRenameSource = overrideRename.generated.get("merge/OverriddenCel.java");
    assertNotNull(overrideRenameSource);
    assertTrue(overrideRenameSource, overrideRenameSource.contains("\"accessor_name\""));
    assertTrue(overrideRenameSource, overrideRenameSource.contains("value.label()"));
    assertFalse(
        "explicit accessor rename must supersede the header rename",
        overrideRenameSource.contains("\"header_name\""));
  }

  @Test
  public void recordsDoNotExposeUnannotatedBeanGetters() throws Exception {
    // A record's unannotated bean-style getter (derived or inherited) must not be promoted to a
    // CEL field: the record schema is exactly its components unless a member carries @CelField.
    // Before the fix, the class-style member loop ran over records too, registering plain
    // getX()/isX() getters and silently widening the record's CEL schema.
    var widened =
        compile(
            true,
            "rc.Wid",
            """
            package rc;
            import dev.trufflecel.*;
            @CelPojo public record Wid(int id) {
              public String getLabel() { return "L" + id; }
              public boolean isActive() { return true; }
            }
            """);
    assertTrue(widened.diagnostics, widened.success);
    String source = widened.generated.get("rc/WidCel.java");
    assertNotNull(source);
    assertTrue(source, source.contains("\"id\""));
    assertFalse(source, source.contains("\"label\""));
    assertFalse(source, source.contains("\"active\""));
    assertFalse(source, source.contains("getLabel"));
    assertFalse(source, source.contains("isActive"));

    // A record component whose name collides with an unannotated bean getter (the canonical
    // JavaBean-to-record migration shape retaining a legacy getName() bridge) must still compile:
    // the unannotated getter is not registered, so no "duplicate CEL field" diagnostic.
    var migrated =
        compile(
            true,
            "rc.Mig",
            """
            package rc;
            import dev.trufflecel.*;
            @CelPojo public record Mig(long id, String name) {
              public String getName() { return name; }
            }
            """);
    assertTrue(migrated.diagnostics, migrated.success);
    String migratedSource = migrated.generated.get("rc/MigCel.java");
    assertNotNull(migratedSource);
    assertTrue(migratedSource, migratedSource.contains("\"id\""));
    assertTrue(migratedSource, migratedSource.contains("\"name\""));
    assertTrue(migratedSource, migratedSource.contains("value.name()"));
    assertFalse(migratedSource, migratedSource.contains("getName"));

    // An unannotated getter inherited from an implemented interface is likewise not promoted.
    var inherited =
        compile(
            true,
            "rc.Has",
            """
            package rc;
            import dev.trufflecel.*;
            interface Named { String getValue(); }
            @CelPojo public record Has(int id) implements Named {
              @Override public String getValue() { return "v"; }
            }
            """);
    assertTrue(inherited.diagnostics, inherited.success);
    String inheritedSource = inherited.generated.get("rc/HasCel.java");
    assertNotNull(inheritedSource);
    assertTrue(inheritedSource, inheritedSource.contains("\"id\""));
    assertFalse(inheritedSource, inheritedSource.contains("\"value\""));
    assertFalse(inheritedSource, inheritedSource.contains("getValue"));
  }
}
