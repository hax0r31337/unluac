local obj = make()
obj:init("name", 42)
local value = obj:get()
obj.child:set(value + 1)
if obj:valid() then
    obj:emit(obj:get(), obj.child:get())
end
local s = ("hello"):upper()
return obj:finish(s)
