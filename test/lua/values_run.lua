-- Values that are compiled to jumps, inside of other ones and next to
-- statements that look like them.
local function id(...) return ... end
local function count(t) return #t end

local function operands(n, g)
  local v = 0
  v = (n < 4 and id(n > 2)) or g print(v)
  v = (n < 4 or id(n > 7)) and g print(v)
  v = (n < 4 or n > 7 or id(n == 5)) and g print(v)
  v = not (n < 4) and (id(n == 5) or g) print(v)
  v = ((n < 4 or id(n)) and g) or n print(v)
  v = (n == 1 or g) and (n ~= 5 or id(n)) print(v)
end
operands(1, 2) operands(5, 6) operands(5, nil) operands(9, 3) operands(2, false)

local function nested(n)
  print(n and (count({id(), k = id(1) and 1}) == 1), nil)
  print((n and id(false)) or id(n and 3, id(4) and 1))
  global = id(1) and (global or id(5))
  print(global, count({id(1) or 2, k = {x = n and 3}}))
  global = nil
end
nested(1) nested(nil)

-- An if-statement in front of the `or` is not a part of it.
local store = {res = {}}
local function default(key, set)
  local s
  if id(set) then s = id(set == 1) end
  s = s or id("x")
  print(s)
  local entry = store.res[key]
  if not entry then
    store.res[key] = {}
    entry = store.res[key]
  end
  print(type(entry), store.res[key] == entry)
  local pic = store[key]
  if not pic then
    local model = id(key)
    local data = id(model, {})
    pic = id(data)
  end
  print(pic)
end
default(1) default(1, 1) default(2, 2)

-- A register that is a loop's in one branch, and a variable's in another.
local next_of = {a = "b", b = "c"}
local function branches(v, t)
  if v == "a" then
    local x = id(v)
    while x do print(x) x = next_of[x] end
  elseif v == 2 then
    for i, k in ipairs(t or {5}) do print(i, k) end
  elseif v == 3 then
    for i = v, v + 1 do print(i) end
  end
end
branches("a") branches(2) branches(2, {7, 8}) branches(3)

local function reused(self)
  local text = self.d and id(1) or id(2)
  self.a = text
  text = self.e and id(3) or id(4)
  self.b = text
  local optional = {a = text}
  if self.d ~= nil then optional.d = self.d end
  local unused = id(self.a) or nil
  return self.a .. self.b .. tostring(optional.d)
end
print(reused({}), reused({d = 1}), reused({e = 1}))
