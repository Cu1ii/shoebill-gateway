-- release_and_settle.lua
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local req_id = ARGV[1]
local group_tpm = tonumber(ARGV[2])
local est_tokens = tonumber(ARGV[3])
local actual_tokens = tonumber(ARGV[4])
local got = redis.call('SET', KEYS[4], '1', 'NX', 'PX', 86400000)
if not got then
  local cur = tonumber(redis.call('HGET', KEYS[3], 'tokens') or '') or 0
  return { 0, string.format('%.6f', cur) }
end
redis.call('ZREM', KEYS[1], req_id)
redis.call('ZREM', KEYS[2], req_id)
if redis.call('EXISTS', KEYS[5]) == 1 then
  redis.call('HSET', KEYS[5], 'state', 'RELEASED')
end
local after = 0
if group_tpm > 0 then
  local h = redis.call('HMGET', KEYS[3], 'tokens', 'last_refill_ms')
  local tokens = tonumber(h[1] or '')
  local last_ms = tonumber(h[2] or '')
  if tokens == nil or last_ms == nil then
    tokens = group_tpm
  else
    local elapsed = math.max(0, now_ms - last_ms)
    tokens = math.min(group_tpm, tokens + elapsed * group_tpm / 60000.0)
  end
  after = math.min(group_tpm, tokens + (est_tokens - actual_tokens))
  redis.call('HSET', KEYS[3],
    'tokens', string.format('%.6f', after),
    'last_refill_ms', string.format('%.0f', now_ms)
  )
end
return { 1, string.format('%.6f', after) }
