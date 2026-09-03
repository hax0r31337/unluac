local x, y = ...
local a = x == 1
local b = x < 1
local c = x >= 1
local d = x ~= "s"
local e = not (x < 1)
local f = x == 1 and y or 2
local g = x < 2.5
local h = x == y
local i = x > y
local j = x <= 1 or y
return a, b, c, d, e, f, g, h, i, j
