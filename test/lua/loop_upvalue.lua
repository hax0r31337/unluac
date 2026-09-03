local i = 0
local fns = {}
repeat
  local j = i
  fns[#fns + 1] = function()
    return j
  end
  i = i + 1
until i >= 3
while i < 6 do
  local k = i
  fns[#fns + 1] = function()
    return k
  end
  i = i + 1
end
for n = 1, 3 do
  local m = n
  fns[#fns + 1] = function()
    return m
  end
end
for _, v in ipairs(fns) do
  local w = v
  fns[#fns + 1] = function()
    return w
  end
  if #fns > 20 then
    break
  end
end
return fns
