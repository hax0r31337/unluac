local total = 0
for i = 1, 10 do
    total = total + i
end
for i = start(), limit(), 2 do
    total = total + i * i
    if total > CAP then
        break
    end
end
for i = #list, 1, -1 do
    total = total - list[i]
end
return total
