local x = tonumber(a)
local y = tonumber(b)
while x > 0 and y < 100 do
    x = x - step(x)
    y = y + step(y)
end
while x > 0 or y > 0 do
    x = x - 1
    y = y - 1
    if x == y then
        break
    end
end
repeat
    x = x + 1
until x >= 10 or done(x)
return x, y
