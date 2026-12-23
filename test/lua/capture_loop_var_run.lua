-- Closures that capture for-loop variables directly, including from a nested
-- function whose own loop variable lands in the same register.
local function build(t)
  local fns = {}
  for i = 1, 3 do
    fns[#fns + 1] = function(y)
      for j = 1, 2 do
        y = y + i * j
      end
      return y
    end
  end
  for k, v in ipairs(t) do
    fns[#fns + 1] = function(y)
      return k + v + y
    end
  end
  return fns
end
for n, f in ipairs(build({10, 20})) do
  print(n, f(1), f(2))
end
