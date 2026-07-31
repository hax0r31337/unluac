-- Optimizer closure-capture cases (PLAN.md Phase 1): a definition of a
-- variable captured as an upvalue must never be folded or deleted -- the
-- closure observes the variable by reference, from any call site and even
-- after the function returns.

-- capture-then-call: bump/get observe every intermediate value of n.
local function counter()
  local n = 0
  local function get()
    return n
  end
  local function bump()
    n = n + 1
  end
  n = 10
  print(get())
  n = 20
  bump()
  return get(), n
end

-- capture-then-overwrite: acc is overwritten after add is handed out; the
-- definition feeding f(add) must survive.
local function fold(f)
  local acc = 0
  local function add(x)
    acc = acc + x
  end
  f(add)
  acc = acc + 1
  return acc
end

-- capture-in-skipped-statement: the assignment creating c captures t, so the
-- definition of t must not be folded across it into print.
local function skipped(a)
  local t = a + 1
  local c = function() return t end
  print(t)
  return c
end

return counter, fold, skipped
