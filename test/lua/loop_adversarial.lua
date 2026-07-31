local total = 0
for i = 1, 10 do
    local j = i
    while j > 0 do
        j = j - 1
        if j == i - 2 then
            break
        end
        total = total + j
    end
    if total > limit() then
        break
    end
end
while poll(total) do
    total = total - 1
end
while true do
    local x = fetch()
    if x == nil then
        break
    end
    total = total + x
end
repeat
    for k = 1, 3 do
        if k == 2 and flag(k) then
            break
        end
        total = total + k
    end
    total = total - 1
until total <= 0
return total
