# My vibe coded changes to unluac

- builds with gradle
- tests: `./gradlew roundtrip` compiles `test/lua/` with the system
  `luac5.1`/`luac5.3`, decompiles, and verifies the round-trip
  (known failures are tracked in `test/expected-fail.txt`)
- **Aggressive assignment elimination (on by default)**: a post-decompilation
  peephole pass that folds throwaway temporaries back into the statement that
  consumes them, the way a modern decompiler does. The Lua compiler constantly
  loads a global/field into a register only to immediately call or index it,
  reusing the same register over and over; unluac's whole-function register
  model turns each load into its own noisy assignment. This pass cleans that up:

  ```lua
  -- before (verbatim register-by-register output)
  L1 = read_u32
  L2 = buffer
  L3 = i * 4
  L2 = L2 + L3
  L1 = L1(L2) & 0xFFFFFFFF
  L4 = write_u32
  L5 = handle
  L4(L5, value)
  L4 = string.gsub
  L5 = name
  L4 = L4(L5, "\\", "/")

  -- after (default)
  L2 = buffer + i * 4
  L1 = read_u32(L2) & 0xFFFFFFFF
  write_u32(handle, value)
  L4 = string.gsub(name, "\\", "/")
  ```

  The transform is conservative and behaviour-preserving. A definition
  `L = value` is folded into the statement that consumes it only when `L` is read
  exactly once, `L` is provably dead afterwards, and moving `value` to the read
  reorders no side effect — either the read is at the first-evaluated (head)
  position of the very next statement, or `value` is pure and every statement
  skipped over is a side-effect-free local assignment that doesn't clobber what
  `value` reads (and nothing before the read performs a call). So it never moves
  a value across a function call, method-call sugar (`obj:m()`) is preserved, and
  meaningful results read more than once stay as readable named locals. Verified
  against a 900+ file real-world corpus on Lua 5.1/5.3 with zero recompile or
  runtime regressions versus the verbatim output, including adversarial
  evaluation-order cases. Disable it with `--no-eliminate`.

  ```
  java -jar unluac.jar --no-eliminate input.luac
  ```

- `--dead-variables` (alias `--readable`): break dense, deeply-nested
  expressions in stripped functions into a sequence of simple, named
  local-variable assignments ("dead" temporaries), trading compactness for
  readability. Off by default; only affects stripped bytecode.

  ```
  java -jar unluac.jar --dead-variables input.luac
  ```

  Example (stripped) — default vs `--dead-variables`:

  ```lua
  -- default
  return n + t.y - u.z

  -- --dead-variables
  L2_4 = t.x
  L3_5 = t.y
  L3_5 = L2_4 + L3_5
  L4_6 = u.z
  L3_5 = L3_5 - L4_6
  return L3_5
  ```
