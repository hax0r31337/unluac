local count = 0
local function bump()
    count = count + 1
    return count
end
bump()
count = 100
local snapshot = count
local function reader()
    return count + snapshot
end
local total = 0
for i = 1, 3 do
    local captured = i * 2
    register(function()
        total = total + captured
    end)
end
count = count + total
return bump, reader, count
