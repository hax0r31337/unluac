# My vibe coded changes to unluac

- builds with gradle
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
