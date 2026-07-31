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

  /**
   * System property enabling the chain-based stripped-mode variable model
   * (PLAN.md Phase 3c) while it is being brought up. Temporary: once the
   * chain model is the default (Phase 3e), this switch is removed.
   */
  public static final String CHAINS_PROPERTY = "unluac.chains";

  public boolean rawstring = false;

  /** Snapshot of {@link #CHAINS_PROPERTY} at construction time. */
  public final boolean chains = Boolean.getBoolean(CHAINS_PROPERTY);

  /**
   * Snapshot of {@link #VERBATIM_PROPERTY} at construction time. When true,
   * both dead-variable expansion and assignment elimination are skipped and
   * output mirrors the bytecode register-for-register.
   */
  public final boolean verbatim = Boolean.getBoolean(VERBATIM_PROPERTY);

}
