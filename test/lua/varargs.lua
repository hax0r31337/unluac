local function pack(...)
    local n = select("#", ...)
    local first, second = ...
    local rest = {...}
    return n, first, second, rest
end

local function forward(...)
    return pack("head", ...)
end

local function tail(...)
    local t = {n = select("#", ...), ...}
    return t
end

return forward(1, 2, 3), tail(...)
