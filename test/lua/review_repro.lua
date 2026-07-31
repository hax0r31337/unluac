local M = {}
function M.update(self, dt)
    if self.velocity.x > MAX_SPEED then
        self.velocity.x = MAX_SPEED
    end
    local dist = math.sqrt(self.x * self.x + self.y * self.y)
    while dist > self.radius and self.alive do
        dist = dist - decay(self, dt)
    end
    for i = 1, #self.items do
        local item = self.items[i]
        if item.count > 0 and not item.locked then
            consume(item)
        end
    end
    local name = self.name or "unknown"
    print(string.format("%s: %f", name, dist))
    return dist > 0 and dist or nil
end
return M
