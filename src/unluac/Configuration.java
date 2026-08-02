package unluac;

public class Configuration {

  /**
   * System property enabling the test-only verbatim mode. Deliberately not a
   * CLI flag: the readable pipeline (dead-variable expansion + assignment
   * elimination) is always on for users; verbatim output exists solely as the
   * correctness oracle for the round-trip harness ({@code unluac.test.RoundTrip}),
   * where bytecode equality of a decompile/recompile cycle only holds with the
   * transforms off.
   */
  public static final String VERBATIM_PROPERTY = "unluac.test.verbatim";

  public boolean rawstring = false;

  /**
   * When false (the default), byte sequences inside Lua strings that form valid
   * UTF-8 are written out as the characters they encode, so that e.g. CJK text
   * reads as "开发者模式: " rather than "\229\188\128\229\143\145...". Bytes that
   * are not part of a well-formed UTF-8 sequence still get the usual decimal
   * escape, so no information is lost and output stays byte-exact for binary
   * strings. Set by {@code --escape-unicode} to restore the old behaviour of
   * escaping every byte above 126.
   *
   * <p>Distinct from {@link #rawstring}, which dumps every high byte verbatim
   * regardless of whether it decodes.
   */
  public boolean escapeUnicode = false;

  /**
   * Snapshot of {@link #VERBATIM_PROPERTY} at construction time. When true,
   * both dead-variable expansion and assignment elimination are skipped and
   * output mirrors the bytecode register-for-register.
   */
  public final boolean verbatim = Boolean.getBoolean(VERBATIM_PROPERTY);

}
