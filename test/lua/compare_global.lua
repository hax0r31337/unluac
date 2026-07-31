local speed = tonumber(input)
if speed > MAX_SPEED then
    speed = MAX_SPEED
end
if speed < MIN_SPEED then
    speed = MIN_SPEED
end
if speed == TARGET then
    print("on target")
elseif speed >= LIMIT then
    print("over limit")
end
return speed
