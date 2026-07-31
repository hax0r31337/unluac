-- Phase 2: definitions fold into if conditions and for-loop bounds.

-- Adjacent load feeding only the condition: folds into the if.
local function clamp(self)
    if self.velocity.x > MAX_SPEED then
        self.velocity.y = 0
    end
    return self
end

-- Body READS the register that feeds the condition: must not fold.
local function drain(self)
    local level = self.tank.level
    if level > CAP then
        report(level)
    end
    return self.tank
end

-- Body WRITES the register that feeds the condition (register reuse):
-- flow-insensitive counting must stay conservative and keep it correct.
local function reuse(self)
    local t = self.mode
    if t == "auto" then
        t = self.fallback
        apply(t)
    end
    return self.mode
end

-- elseif chain: only the head condition may consume a definition above it.
local function grade(self)
    if self.score > HIGH then
        return "high"
    elseif self.score > LOW then
        return "mid"
    else
        return "low"
    end
end

-- Numeric for bounds are evaluated once at loop entry: loads fold into them.
local function total(self)
    local sum = 0
    for i = self.first, self.last, self.stride do
        sum = sum + at(self, i)
    end
    return sum
end

-- Generic for iterator triple: same, evaluated once at entry.
local function walk(self)
    for k, v in pairs(self.slots) do
        touch(k, v)
    end
end

-- While conditions re-evaluate each iteration: the definition must survive
-- in front of the loop, never fold into the condition.
local function spin(self)
    local limit = self.limit
    while limit > count() do
        step(self)
    end
    return limit
end

return clamp, drain, reuse, grade, total, walk, spin
