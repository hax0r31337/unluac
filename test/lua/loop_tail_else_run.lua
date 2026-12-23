-- `while true` loops that end in an if-else: the jump over the else branch is
-- threaded to the loop head, or lands on the loop's own exit.
local n = 0
while true do
  if n > 3 then
    break
  end
  n = n + 1
  if n == 2 then
    print("two")
  else
    print("n", n)
  end
end
while true do
  if n > 0 then
    n = n - 1
    print("down", n)
    if n == 9 then
      print("nine")
    end
  else
    break
  end
end
print("end", n)
