# My vibe coded changes to unluac

- builds with gradle (run it with a JDK 21 or older, e.g.
  `JAVA_HOME=/usr/lib/jvm/zulu-21 ./gradlew ...`; Gradle 8.10 cannot compile
  the build script under Java 25)
- **Lua 5.4 support**: the 5.4 chunk format (varint sizes, new constant
  tags, upvalue kinds, absolute line info) and the full 5.4 instruction set
  (7-bit opcodes, the k flag, immediates, `LOADI`/`LOADF`, the K-operand and
  immediate arithmetic forms with their `MMBIN*` dispatch, `EQK`/`EQI`/`LTI`/
  `LEI`/`GTI`/`GEI`, `LFALSESKIP`/`LOADTRUE`, `GETI`/`GETFIELD`/`SETI`/
  `SETFIELD`, `RETURN0`/`RETURN1`, `TFORPREP` with the 4-slot generic for,
  `TBC`/`<close>`, `VARARGPREP`). luac's folded immediates are reversed from
  the metamethod dispatch operands, so `x - 5`, `3 << x` and `5 + x` print as
  written; integer and float constants keep their subtype (`1` vs `1.0`).
- tests: `./gradlew roundtrip` compiles `test/lua/` with `luac5.1`,
  `luac5.3` and `luac5.4` (the 5.4 compiler built in `bin/lua-5.4.8/` is
  preferred when present; override any of them with `-Dluac5.4=<path>`),
  decompiles, and verifies the round-trip. Corpus files prefixed `53_`/`54_`
  only run from that version on; files named `*_run.lua` are also executed
  (`lua5.1`, `lua5.3`, `lua5.4`) before and after decompilation, and must print
  the same. Known failures are tracked in `test/expected-fail.txt`.
- **Control flow from the jumps themselves**: `unluac.decompile.Structurer`
  parses a function's jumps into nested loops, `if`s and `break`s, and picks
  the reading that explains all of them with the least left over. From 5.2 on
  that includes `goto continue`. A function that can't be expressed gets a
  `-- unluac: ... NOT equivalent ...` comment instead of silently wrong code;
  what remains are mostly `goto`s to a label outside of any loop.
- **Modified 5.4**: `unluac.decompile.Dialect` detects chunks whose generic
  `for` has five hidden registers and whose metamethod events are numbered one
  higher, and reads them accordingly.
- **Readable pipeline (always on, no flags)**: two composed transforms run on
  every decompilation. First, *dead-variable expansion* (stripped functions
  only) names every intermediate step as a local instead of inlining it into
  one dense expression. Then *assignment elimination* — a post-decompilation
  peephole pass — folds the trivial steps back: a definition `L = value` is
  folded into its consumer only when `L` is read exactly once, `L` is provably
  dead afterwards, and moving `value` reorders no side effect. The fixpoint of
  the composition is the intended output: pure load/arithmetic chains collapse,
  while calls and multi-use values stay as named statements.

  Real corpus example (`test/lua/nested_calls.lua`, compiled stripped with
  luac5.1):

  ```lua
  -- original source
  local name = tostring(subject)
  print(string.format("%s: %d/%d", name, tally(name), limit(name)))
  local msg = string.rep(string.sub(name, 1, 3), count(name))
  handle(wrap(msg), unwrap(msg, find(msg, "x")))
  return msg

  -- decompiled (default pipeline)
  local L0_0, L1_1
  L0_0 = tostring(subject)
  print(string.format("%s: %d/%d", L0_0, tally(L0_0), limit(L0_0)))
  L1_1 = string.rep(string.sub(L0_0, 1, 3), count(L0_0))
  handle(wrap(L1_1), unwrap(L1_1, find(L1_1, "x")))
  return L1_1
  ```

  The elimination is conservative and behaviour-preserving: it never moves a
  value across a function call, never folds a definition of a variable that a
  closure captures (the closure observes it by reference), preserves
  method-call sugar (`obj:m()`), and keeps values read more than once as named
  locals. A definition whose only consumer is the function's final `return`
  also folds (end of function proves the register dead). There are no CLI
  toggles for any of this; the only way to get verbatim register-by-register
  output is the test-only oracle switch used by the round-trip harness (see
  `unluac.Configuration.VERBATIM_PROPERTY`).
- **Readable control flow and spacing (always on)**: after elimination,
  `unluac.decompile.Restructurer` reorders branches without changing what is
  evaluated or when. Exiting branches come first as guards and their `else` is
  flattened; a long `if` that ends a function becomes an early `return`;
  `if not c then A else B end` becomes `if c then B else A end`; and
  `while true do if c then break end ...` becomes `while not c do ...`. Chains
  of short `elseif` arms that each return stay together. Statements spanning
  several lines are set off by blank lines, except that a local stays attached
  to the `if` or loop that tests it:

  ```lua
  -- before
  if x then
    local y = x * 2
    show("y", y)
    if y > 4 then
      show("big", y)
    end
  else
    return "none"
  end

  -- after
  if not x then
    return "none"
  end

  local y = x * 2
  show("y", y)

  if y > 4 then
    show("big", y)
  end
  ```

  `<`, `<=` etc. are never flipped (`not (a < b)` is not `a >= b` for NaN), and
  a branch is only flattened when its locals cannot shadow anything after it.
