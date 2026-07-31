local M = {}

M.VERSION = "1.0"

function M.add(a, b)
    return a + b
end

function M.scale(t, factor)
    for i = 1, #t do
        t[i] = t[i] * factor
    end
    return t
end

local cache = {}

function M.memo(key)
    local hit = cache[key]
    if hit ~= nil then
        return hit
    end
    local computed = compute(key)
    cache[key] = computed
    return computed
end

return M
