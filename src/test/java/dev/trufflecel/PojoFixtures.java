package dev.trufflecel;

import java.time.*;
import java.util.*;
import org.jspecify.annotations.Nullable;

public final class PojoFixtures {
  private PojoFixtures() {}

  public enum State {
    ACTIVE,
    DISABLED
  }

  @CelPojo("example.Address")
  public record Address(@CelField("zip") int postalCode, String street) {}

  @CelPojo("example.User")
  public record User(
      long id,
      @Nullable List<Address> addresses,
      @Nullable Map<String, List<Integer>> groups,
      @Nullable State state,
      byte @Nullable [] payload,
      @CelField(ignore = true) @Nullable Object ignored) {}

  @CelPojo
  public record Envelope(User user) {}

  @CelPojo("example.PairUser")
  public record PairUser(User a, User b) {}

  // A JavaBean-to-record migration shape: @CelField lives on accessor bodies rather than on
  // record component headers, exercising rename, derived-accessor exposure, and ignore.
  @CelPojo("example.Migrated")
  public record Migrated(long id, String name) {
    @CelField("display_name")
    @Override
    public String name() {
      return name;
    }

    @CelField(ignore = true)
    public String secret() {
      return "hidden";
    }

    @CelField("upper")
    public String upperName() {
      return name.toUpperCase(Locale.ROOT);
    }
  }

  @CelPojo
  public static final class Bean {
    public int count;

    // Deliberately mutable static: the processor must ignore static fields, final or not.
    @SuppressWarnings("NonFinalStaticField")
    public static int unrelated;

    @CelField(ignore = true)
    public @Nullable Object ignored;

    private String label;

    public Bean(String label) {
      this.label = label;
    }

    public String getLabel() {
      return label;
    }

    public void setLabel(String label) {
      this.label = label;
    }

    public boolean isReady() {
      return true;
    }

    public Boolean isEnabled() {
      return Boolean.TRUE;
    }

    public String getURL() {
      return "https://example.test";
    }

    @CelField("renamed")
    public int custom() {
      return 4;
    }

    @CelField(ignore = true)
    public @Nullable Object getIgnored() {
      return ignored;
    }

    public int size() {
      return 1;
    }
  }

  @CelPojo
  public static final class Recursive {
    public @Nullable Recursive next;
    public List<Recursive> children = List.of();
  }

  @CelPojo
  public record Scalars(
      byte a,
      short b,
      int c,
      long d,
      float e,
      double f,
      boolean g,
      char h,
      Byte i,
      Short j,
      Integer k,
      Long l,
      Float m,
      Double n,
      Boolean o,
      Character p,
      String q,
      UInt r,
      Bytes s,
      Instant t,
      Duration u) {}
}
