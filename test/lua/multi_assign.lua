local a, b, c = 1, 2
a, b = b, a
local x, y = swap(a, b)
x, y, a = y, x
local t = {}
t.p, t.q = x, y
t[a], t[b] = t[b], t[a]
local m, n = f()
return a, b, c, x, y, m, n
