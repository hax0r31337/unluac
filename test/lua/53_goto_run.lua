-- Jumps to the end of a loop, from inside of it and of loops within it.
local seen, ignored = {}, {b = true}

local function names(t, rules)
  local result = {}
  for name, value in pairs(t) do
    if ignored[name] then goto continue end
    if not seen[name] then
      for _, rule in ipairs(rules) do
        if name:match(rule) then
          ignored[name] = true
          goto continue
        end
      end
      seen[name] = true
    end
    if type(value) == "number" then result[#result + 1] = name end
    ::continue::
  end
  table.sort(result)
  return table.concat(result, ",")
end
local t = {a = 1, b = 2, cc = 3, d = "x", e = 5}
print(names(t, {"c"}), names(t, {}))

local getters = {}
for i = 1, 6 do
  local square = i * i
  if i % 2 == 0 then
    getters[#getters + 1] = function() return i + square end
    if i == 4 then goto continue end
    print("even", i)
  end
  for j = 1, i do
    if j == 3 then goto continue end
    if (i + j) % 4 == 0 then goto next_j end
    print(i, j)
    ::next_j::
  end
  print("end of", i)
  ::continue::
end
for _, get in ipairs(getters) do print(get()) end
print(({["goto"] = 1})["goto"])
