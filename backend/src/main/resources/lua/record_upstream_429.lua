-- record_upstream_429.lua
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local cooldown_ms = tonumber(ARGV[1]); if not cooldown_ms or cooldown_ms <= 0 then cooldown_ms = 2000 end
local step = tonumber(ARGV[2]); if not step or step <= 0 then step = 0.8 end
local min_factor = tonumber(ARGV[3]); if not min_factor or min_factor <= 0 then min_factor = 0.5 end
local recover_after_ms = tonumber(ARGV[4]); if not recover_after_ms or recover_after_ms <= 0 then recover_after_ms = 60000 end
local recover_step = tonumber(ARGV[5]); if not recover_step or recover_step <= 0 then recover_step = 0.1 end

local d = redis.call('HMGET', KEYS[1], 'anchor_factor', 'last_429_ms')
local anchor = tonumber(d[1] or '') or 1.0
local last429 = tonumber(d[2] or '') or 0
local cur = anchor
if last429 > 0 and (now_ms - last429) > recover_after_ms then
  cur = math.min(1.0, anchor + recover_step * (now_ms - last429 - recover_after_ms) / 60000.0)
end
if last429 > 0 and (now_ms - last429) < cooldown_ms then
  redis.call('HSET', KEYS[1], 'factor', string.format('%.6f', cur))
  return { string.format('%.6f', cur), 0, math.floor(last429 + cooldown_ms) }
end
local new_factor = math.max(min_factor, cur * step)
redis.call('HSET', KEYS[1],
  'anchor_factor', string.format('%.6f', new_factor),
  'factor', string.format('%.6f', new_factor),
  'last_429_ms', string.format('%.0f', now_ms)
)
return { string.format('%.6f', new_factor), 1, math.floor(now_ms + cooldown_ms) }
