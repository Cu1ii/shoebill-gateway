-- quota_check_and_inc.lua (micro-USD integer accounting; 1 USD = 1,000,000 micro-USD)
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local mode = ARGV[1]
local limit_micro = tonumber(ARGV[2]) or -1
local period_ms = tonumber(ARGV[3]) or 0
local init_start = tonumber(ARGV[4]) or now_ms
local init_used_micro = tonumber(ARGV[5]) or 0
local delta_micro = tonumber(ARGV[6]) or 0

local function read_hash()
  local h = redis.call('HMGET', KEYS[1], 'window_start_ms', 'quota_limit_micro', 'period_ms', 'quota_used_micro')
  return tonumber(h[1] or '') or init_start,
         tonumber(h[2] or '') or limit_micro,
         tonumber(h[3] or '') or period_ms,
         tonumber(h[4] or '') or 0
end

if redis.call('EXISTS', KEYS[1]) == 0 or mode == 'reset' then
  local start_ms = init_start
  local used = init_used_micro
  redis.call('HMSET', KEYS[1],
    'window_start_ms', string.format('%.0f', start_ms),
    'quota_limit_micro', string.format('%.0f', limit_micro),
    'period_ms', string.format('%.0f', period_ms),
    'quota_used_micro', string.format('%.0f', used),
    'updated_ms', string.format('%.0f', now_ms)
  )
  redis.call('PERSIST', KEYS[1])
  if mode == 'reset' then
    local remaining = limit_micro == -1 and -1 or math.max(0, limit_micro - used)
    local reset_ms = period_ms > 0 and (start_ms + period_ms) or -1
    return { 1, limit_micro, math.floor(used), math.floor(remaining), math.floor(start_ms), math.floor(reset_ms) }
  end
end

local start_ms, cur_limit, cur_period, used = read_hash()
if period_ms > 0 then cur_period = period_ms end
if cur_limit ~= limit_micro then cur_limit = limit_micro end
if cur_period > 0 and now_ms >= start_ms + cur_period then
  local k = math.floor((now_ms - start_ms) / cur_period)
  start_ms = start_ms + k * cur_period
  used = 0
  redis.call('HMSET', KEYS[1],
    'window_start_ms', string.format('%.0f', start_ms),
    'quota_used_micro', '0'
  )
end

local remaining = cur_limit == -1 and -1 or math.max(0, cur_limit - used)
local reset_ms = cur_period > 0 and (start_ms + cur_period) or -1

if mode == 'deduct' then
  if delta_micro > 0 then
    used = redis.call('HINCRBY', KEYS[1], 'quota_used_micro', math.floor(delta_micro))
  end
  remaining = cur_limit == -1 and -1 or math.max(0, cur_limit - used)
  redis.call('HMSET', KEYS[1],
    'window_start_ms', string.format('%.0f', start_ms),
    'period_ms', string.format('%.0f', cur_period),
    'quota_limit_micro', string.format('%.0f', cur_limit),
    'quota_used_micro', string.format('%.0f', used),
    'updated_ms', string.format('%.0f', now_ms)
  )
  redis.call('PERSIST', KEYS[1])
  return { 1, cur_limit, math.floor(used), math.floor(remaining), math.floor(start_ms), math.floor(reset_ms) }
end

-- mode == 'check': allow as long as remaining > 0 micro-USD (avoid over-blocking from max_tokens)
local ok_flag = 0
if cur_limit == -1 or (cur_limit - used) > 0 then
  ok_flag = 1
end
redis.call('HMSET', KEYS[1],
  'window_start_ms', string.format('%.0f', start_ms),
  'quota_limit_micro', string.format('%.0f', cur_limit),
  'period_ms', string.format('%.0f', cur_period),
  'quota_used_micro', string.format('%.0f', used),
  'updated_ms', string.format('%.0f', now_ms)
)
redis.call('PERSIST', KEYS[1])
return { ok_flag, cur_limit, math.floor(used), math.floor(remaining), math.floor(start_ms), math.floor(reset_ms) }
