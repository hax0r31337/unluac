package unluac.test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import unluac.Configuration;
import unluac.Main;

/**
 * Round-trip regression harness (PLAN.md Phase 0).
 *
 * Each corpus file under test/lua/ is exercised 6 ways -- {5.1, 5.3, 5.4} x
 * {stripped, unstripped} -- and each way runs two checks:
 *
 * A corpus file whose name starts with a version prefix ("53_", "54_") uses
 * syntax that older compilers reject, and is only exercised from that
 * version on.
 *
 * - oracle: transforms disabled (verbatim decompilation). The decompiled
 *   source is recompiled (and re-stripped, in stripped mode) and the bytecode
 *   must match the original. This is the correctness oracle that catches
 *   dropped or duplicated statements in the core decompiler.
 *
 * - pipeline: the intended default pipeline (dead-variable expansion +
 *   assignment elimination). The output must recompile without errors and
 *   decompiling the recompiled bytecode must reproduce the same source text
 *   (fixpoint). This catches transform-introduced corruption without
 *   requiring bytecode equality, which the transforms legitimately break.
 *
 * - run: only for corpus files named "*_run.lua", which are complete programs.
 *   The original bytecode and the pipeline output are executed (lua5.1/...,
 *   overridable with -Dlua5.1=<path>) and must print the same. This catches
 *   transforms that change behaviour yet reach a fixpoint.
 *
 * Known failures are listed in test/expected-fail.txt (one test id per line,
 * '#' comments allowed). A listed test that fails is reported but does not
 * fail the suite; a listed test that *passes* fails the suite so the entry
 * gets removed as phases fix things.
 */
public class RoundTrip {

  private static final String CORPUS_DIR = "test/lua";
  private static final String EXPECTED_FAIL_FILE = "test/expected-fail.txt";
  private static final String WORK_DIR = "build/roundtrip";

  private static final int[] VERSIONS = {0x51, 0x53, 0x54};
  private static final boolean[] STRIPPED = {false, true};

  private enum Status { PASS, FAIL, XFAIL, XPASS }

  public static void main(String[] args) throws IOException {
    File corpus = new File(args.length > 0 ? args[0] : CORPUS_DIR);
    File work = new File(WORK_DIR);
    work.mkdirs();

    String[] sources = corpus.list((dir, name) -> name.endsWith(".lua"));
    if(sources == null || sources.length == 0) {
      System.err.println("No corpus files found in " + corpus);
      System.exit(1);
    }
    Arrays.sort(sources);

    Set<String> expectedFail = loadExpectedFail();
    Set<String> seen = new LinkedHashSet<>();
    List<String> failures = new ArrayList<>();
    List<String> unexpectedPasses = new ArrayList<>();
    int pass = 0, xfail = 0;

    for(String source : sources) {
      String name = source.substring(0, source.length() - ".lua".length());
      int minVersion = minVersion(name);
      for(int version : VERSIONS) {
        if(version < minVersion) continue;
        LuaSpec spec = new LuaSpec(version);
        String versionName = (version >> 4) + "." + (version & 0xF);
        for(boolean stripped : STRIPPED) {
          String mode = stripped ? "stripped" : "plain";
          String base = WORK_DIR + "/" + name + "." + versionName + "." + mode;
          String orig = base + ".orig.luac";
          String compileError = null;
          try {
            LuaC.compile(spec, corpus.getPath() + "/" + source, orig, stripped);
          } catch(IOException e) {
            compileError = e.getMessage();
          }
          String[] checks = name.endsWith("_run")
            ? new String[] {"oracle", "pipeline", "run"}
            : new String[] {"oracle", "pipeline"};
          for(String check : checks) {
            String id = name + "@" + versionName + "-" + mode + ":" + check;
            seen.add(id);
            String reason;
            if(compileError != null) {
              reason = "corpus compile failed: " + compileError;
            } else if(check.equals("oracle")) {
              reason = runOracle(spec, stripped, orig, base);
            } else if(check.equals("run")) {
              reason = runBehaviour(spec, orig, base);
            } else {
              reason = runPipeline(spec, stripped, orig, base);
            }
            Status status = classify(reason == null, expectedFail.contains(id));
            switch(status) {
              case PASS:
                pass++;
                System.out.println("ok    " + id);
                break;
              case XFAIL:
                xfail++;
                System.out.println("xfail " + id + " (" + reason + ")");
                break;
              case FAIL:
                failures.add(id);
                System.out.println("FAIL  " + id + " (" + reason + ")");
                break;
              case XPASS:
                unexpectedPasses.add(id);
                System.out.println("XPASS " + id + " -- passes but is listed in " + EXPECTED_FAIL_FILE + "; remove the entry");
                break;
            }
          }
        }
      }
    }

    List<String> stale = new ArrayList<>();
    for(String id : expectedFail) {
      if(!seen.contains(id)) {
        stale.add(id);
      }
    }

    System.out.println();
    System.out.println("passed " + pass + ", expected failures " + xfail
        + ", unexpected failures " + failures.size()
        + ", unexpected passes " + unexpectedPasses.size()
        + (stale.isEmpty() ? "" : ", stale expected-fail entries " + stale.size()));
    if(!failures.isEmpty() || !unexpectedPasses.isEmpty() || !stale.isEmpty()) {
      for(String id : failures) {
        System.out.println("unexpected failure: " + id);
      }
      for(String id : unexpectedPasses) {
        System.out.println("unexpected pass (remove from " + EXPECTED_FAIL_FILE + "): " + id);
      }
      for(String id : stale) {
        System.out.println("stale entry in " + EXPECTED_FAIL_FILE + " (matches no test): " + id);
      }
      System.exit(1);
    }
  }

  /** The lowest Lua version a corpus file compiles with, from its name prefix. */
  private static int minVersion(String name) {
    if(name.length() >= 3 && name.charAt(0) == '5' && Character.isDigit(name.charAt(1)) && name.charAt(2) == '_') {
      return 0x50 + (name.charAt(1) - '0');
    }
    return 0;
  }

  private static Status classify(boolean passed, boolean expectedToFail) {
    if(passed) {
      return expectedToFail ? Status.XPASS : Status.PASS;
    } else {
      return expectedToFail ? Status.XFAIL : Status.FAIL;
    }
  }

  /**
   * Verbatim decompile -> recompile (-> strip) -> bytecode must equal the
   * original. Returns null on success, otherwise a failure reason.
   */
  private static String runOracle(LuaSpec spec, boolean stripped, String orig, String base) {
    String decompiled = base + ".oracle.lua";
    String recompiled = base + ".oracle.luac";
    try {
      Main.decompile(orig, decompiled, verbatimConfig());
    } catch(Throwable e) {
      return "decompile threw " + describe(e);
    }
    try {
      LuaC.compile(spec, decompiled, recompiled, stripped);
    } catch(IOException e) {
      return "recompile failed";
    }
    try {
      if(!Compare.bytecode_equal(orig, recompiled)) {
        return "bytecode differs";
      }
    } catch(Throwable e) {
      return "bytecode compare threw " + describe(e);
    }
    return null;
  }

  /**
   * Default-pipeline decompile -> recompile (-> strip) -> decompile again;
   * the second decompilation must be textually identical to the first
   * (fixpoint). Returns null on success, otherwise a failure reason.
   */
  private static String runPipeline(LuaSpec spec, boolean stripped, String orig, String base) {
    String first = base + ".p1.lua";
    String recompiled = base + ".p1.luac";
    String second = base + ".p2.lua";
    try {
      Main.decompile(orig, first, pipelineConfig());
    } catch(Throwable e) {
      return "decompile threw " + describe(e);
    }
    try {
      LuaC.compile(spec, first, recompiled, stripped);
    } catch(IOException e) {
      return "output does not recompile";
    }
    try {
      Main.decompile(recompiled, second, pipelineConfig());
    } catch(Throwable e) {
      return "second decompile threw " + describe(e);
    }
    try {
      if(!Arrays.equals(Files.readAllBytes(new File(first).toPath()),
                        Files.readAllBytes(new File(second).toPath()))) {
        return "not a fixpoint (second decompile differs)";
      }
    } catch(IOException e) {
      return "could not read outputs: " + e.getMessage();
    }
    return null;
  }

  /**
   * Executes the original bytecode and its default-pipeline decompilation;
   * both must succeed with the same output. Returns null on success,
   * otherwise a failure reason.
   */
  private static String runBehaviour(LuaSpec spec, String orig, String base) {
    String decompiled = base + ".run.lua";
    try {
      Main.decompile(orig, decompiled, pipelineConfig());
    } catch(Throwable e) {
      return "decompile threw " + describe(e);
    }
    try {
      byte[] expected = execute(spec, orig, base + ".run.expected.txt");
      byte[] actual = execute(spec, decompiled, base + ".run.actual.txt");
      return Arrays.equals(expected, actual) ? null : "behaviour differs";
    } catch(IOException e) {
      return e.getMessage();
    }
  }

  private static byte[] execute(LuaSpec spec, String chunk, String output) throws IOException {
    String lua = System.getProperty(spec.getLuaName(), spec.getLuaName());
    File out = new File(output);
    Process p = new ProcessBuilder(lua, chunk).redirectErrorStream(true).redirectOutput(out).start();
    try {
      if(p.waitFor() != 0) {
        throw new IOException("execution failed: " + chunk);
      }
    } catch(InterruptedException e) {
      throw new IOException("interrupted: " + chunk);
    }
    return Files.readAllBytes(out.toPath());
  }

  private static Configuration verbatimConfig() {
    // Verbatim mode is test-only and deliberately unreachable from the CLI;
    // Configuration snapshots the system property at construction time.
    System.setProperty(Configuration.VERBATIM_PROPERTY, "true");
    try {
      return new Configuration();
    } finally {
      System.clearProperty(Configuration.VERBATIM_PROPERTY);
    }
  }

  private static Configuration pipelineConfig() {
    // The always-on pipeline (expansion names every step, elimination folds
    // trivial defs back) is the default configuration.
    return new Configuration();
  }

  private static String describe(Throwable e) {
    String message = e.getMessage();
    return e.getClass().getSimpleName() + (message != null ? ": " + message : "");
  }

  private static Set<String> loadExpectedFail() throws IOException {
    Set<String> expected = new LinkedHashSet<>();
    File file = new File(EXPECTED_FAIL_FILE);
    if(!file.exists()) {
      return expected;
    }
    for(String line : Files.readAllLines(file.toPath())) {
      line = line.trim();
      if(line.isEmpty() || line.startsWith("#")) {
        continue;
      }
      expected.add(line);
    }
    return expected;
  }

}
