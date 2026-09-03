local function make(n)
  return setmetatable({}, {
    __close = function()
      print("closed", n)
    end
  })
end
do
  local a <close> = make(1)
  local b <const> = 42
  local c <close> = make(b)
  print(a, c)
end
local d <close> = make(3)
local e <const> = make(4)
return d, e
