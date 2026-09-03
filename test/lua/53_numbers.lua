local a = 1
local b = 1.0
local c = 0x7fffffffffffffff
local d = -9223372036854775807 - 1
local e = 1e100
local f = 3 // 2
local g = a // b
local h = a / 2
local i = 2 ^ 53
local j = -0.0
local k = 1.5e-7
local l = 100000000000000
local m = 1e15
local n = 0.1
for x = 1.0, 2.0, 0.5 do
  print(x)
end
for x = 10, 1, -1 do
  print(x)
end
for x = a, l do
  print(x)
end
return a, b, c, d, e, f, g, h, i, j, k, l, m, n
