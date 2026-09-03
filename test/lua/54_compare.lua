local x, y = ...
if x == 1 then
  print(1)
end
if x ~= 1 then
  print(2)
end
if x < 1 then
  print(3)
end
if x <= 1 then
  print(4)
end
if x > 1 then
  print(5)
end
if x >= 1 then
  print(6)
end
if x == 1.0 then
  print(8)
end
if x < 2.0 then
  print(9)
end
if x == "s" then
  print(10)
end
if x == y then
  print(11)
end
if x < y then
  print(12)
end
if x <= y then
  print(13)
end
if x == 1 and y == 2 then
  print(14)
end
if x < 1 or y > 2 then
  print(15)
end
if not (x == 300) then
  print(16)
end
while x > 0 do
  x = x - 1
end
repeat
  y = y + 1
until y >= 10
return x, y
