-- Exercises every rewrite in unluac.decompile.Restructurer, including the
-- cases it must leave alone. The ":run" check compares the printed trace.
local function show(...)
  local parts = {}
  for i = 1, select("#", ...) do
    parts[i] = tostring((select(i, ...)))
  end
  print(table.concat(parts, " "))
end
local nan = 0 / 0
values = {false, 0, 1, 2, 3, 5, nan}
local function each(name, f)
  for i = 1, #values do
    show(name, i, f(values[i]))
  end
end

-- else after an exiting branch
each("flatten", function(x)
  if not x then
    return "none"
  else
    local y = x + 1
    show("y", y)
    return y
  end
end)
each("guard_last", function(x)
  if x then
    local y = x * 2
    show("y", y)
    if y > 4 then
      show("big", y)
    end
  else
    return "none"
  end
end)
each("both_exit", function(x)
  if x and x > 1 then
    show("a", x)
    show("b", x)
    show("c", x)
    return x
  else
    return "small"
  end
end)
-- the spliced branch declares a local that shadows one read afterwards
each("shadow", function(x)
  local y = "outer"
  if not x then
    return "none"
  else
    local y = x
    show("inner", y)
  end
  show("after", y)
  return y
end)
each("no_shadow", function(x)
  if x then
    show("some", x)
  else
    return "none"
  end
  show("after", x)
  return x
end)

-- trailing exits
each("hoist", function(x)
  if x and (x < 2 or x == 5) then
    show("one", x)
    show("two", x)
    show("three", x)
    return x
  end
  return nil, "bad"
end)
each("parallel", function(x)
  if x == 1 then
    show("one")
    show("one")
    return 1
  end
  if x == 2 then
    show("two")
    show("two")
    return 2
  end
  return 0
end)
each("tail", function(x)
  show("start")
  if x and not (x < 1) then
    show("one", x)
    if x == 3 or x == 5 then
      for i = 1, x do
        if i > 3 then
          break
        end
        show("i", i)
      end
      show("done")
    end
  end
end)

-- chains
each("dispatch", function(x)
  if x == 1 then
    return "one"
  elseif x == 2 then
    return "two"
  elseif x == 3 then
    show("three")
    return "three"
  else
    return "many"
  end
end)
each("chain", function(x)
  if not x then
    show("none")
  elseif x == 0 then
    show("zero")
  elseif not (x > 1) then
    show("small")
  else
    show("big")
  end
  return x
end)
each("chain_exit", function(x)
  if not x then
    return
  elseif x == 1 then
    show("one")
  elseif x == 2 then
    show("two")
  end
  return x
end)
each("nested_else", function(x)
  if x == 1 then
    show("one")
  else
    show("other")
    if x == 2 then
      show("two")
    else
      return "end"
    end
  end
  return "ok"
end)

-- negated conditions
each("swap", function(x)
  if not x then
    show("no")
  else
    show("yes")
  end
  if not (x and x > 2) then
    show("small")
  else
    show("big")
  end
  if not x or not tostring(x) then
    show("neither")
  else
    show("both")
  end
  return x
end)
each("empty_then", function(x)
  if x == 1 or not x then
  else
    show("not one", x)
  end
  return x
end)

-- loops
each("loops", function(x)
  local n = 0
  while true do
    if n > 3 then
      break
    end
    n = n + 1
    if n == x then
      show("skip", n)
    else
      show("n", n)
    end
    show("next")
  end
  for i = 1, 4 do
    if i ~= x then
      show("i", i)
      show("i", i * 2)
    else
      break
    end
  end
  return n
end)
-- names of locals must not capture upvalues
local cache, hits = {}, 0
local function memo(x)
  local found = cache[x]
  if found then
    hits = hits + 1
    return found
  end
  local made = {}
  for i = 1, 2 do
    local k = i
    made[i] = function(y)
      for j = 1, 2 do
        y = y + k * j
      end
      return y
    end
  end
  cache[x] = made
  return made
end
show("memo", memo(1)[1](5), memo(1)[2](5), memo(2)[2](1), hits)
