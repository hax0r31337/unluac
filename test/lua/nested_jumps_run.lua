-- Loops and breaks in branches of each other.
local kept = {}
local function keep(f) kept[#kept + 1] = f end

local function f(n, limit)
  local steps = 0
  if n > 0 and limit > 0 then
    while true do
      steps = steps + 1
      if steps > limit then
        print("limit", steps)
        break
      else
        while true do
          if n % 2 == 0 then
            n = n / 2
            break
          else
            n = 3 * n + 1
            if n > 50 then return "big", steps end
          end
        end
      end
      if n == 1 then return "one", steps end
    end
  end
  repeat
    local v = steps
    keep(function() v = v + 1 return v end)
    steps = steps + 1
    if steps % 7 == 0 then break end
  until v > 3 or limit < 0 and steps > 2
  return "end", steps
end
for n = 0, 9 do print(n, f(n, 4)) end
print(f(3, -1))
for i = 1, #kept do io.write(kept[i]() + kept[i](), " ") end
print()

local function g(t)
  for _, x in ipairs(t) do
    if x == 1 then
      for i = 1, 3 do
        if i == 2 then break end
        print("i", i)
      end
    elseif x == 2 then
      while x < 5 do
        x = x + 1
        if x == 4 then print("x", x) break end
      end
    else
      print("other", x)
      break
    end
    print("next")
  end
  print("done")
end
g({1, 2, 3, 1}) g({})

local function h(a, b)
  local tag
  if a then
    if a == b then tag = "same" else tag = "differs" end
  end
  print(tag)
end
h(1, 1) h(1, 2) h()
