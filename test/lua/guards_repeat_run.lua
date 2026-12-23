-- A branch must not be spliced into a repeat body if it declares a local: the
-- until condition would resolve `done` to that one and never end the loop.
local function count(x)
  local n = 0
  repeat
    n = n + 1
    local done = n > 2
    print("outer", done)
    if n == x then
      return "early"
    else
      local done = false
      print("inner", done)
    end
  until done
  return n
end
print(count(2))
print(count(9))
