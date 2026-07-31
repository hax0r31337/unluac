local sum = 0
local names = {}
for k, v in pairs(data) do
    names[#names + 1] = k
    sum = sum + v
end
for i, v in ipairs(names) do
    print(i, v)
end
for k in next, data do
    sum = sum + 1
    if k == STOP then
        break
    end
end
return sum, names
