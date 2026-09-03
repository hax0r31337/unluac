local t = {}
t.a = 1
t[1] = 2
t[300] = 3
t["b c"] = 4
t[1.5] = 5
t[t] = 6
local x = t.a + t[1] + t[300] + t["b c"] + t[1.5] + t[t]
local s = "a" .. "b" .. x .. t.a
local function f(...)
  local a, b = ...
  local n = select("#", ...)
  return a, b, n, ...
end
local function g(a, ...)
  return f(a, ...)
end
local function h()
  return
end
local function k(a)
  return a
end
return x, s, f, g, h, k, f(1, 2, 3)
