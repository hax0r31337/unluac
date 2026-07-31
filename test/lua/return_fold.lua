-- Fold-into-final-return cases (PLAN.md Phase 1): a definition whose single
-- use is the final return of the function folds, because reaching the end of
-- the function's outermost block proves the register dead. In stripped mode
-- `L = a > 0 and a or nil; return L` must print as `return a > 0 and a or nil`.

local function clamp(a)
  local r = a > 0 and a or nil
  return r
end

local function sum(x, y)
  local s = x + y
  return s
end

local function pick(t)
  local n = #t
  return t[n]
end

return clamp, sum, pick
