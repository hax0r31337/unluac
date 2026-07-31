local name = tostring(subject)
print(string.format("%s: %d/%d", name, tally(name), limit(name)))
log(string.format("nested %s", string.format("%d%%", pct(score(name)))))
local msg = string.rep(string.sub(name, 1, 3), count(name))
handle(wrap(msg), unwrap(msg, find(msg, "x")))
return msg
