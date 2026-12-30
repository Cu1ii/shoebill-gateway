-- renew_leases.lua
local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local ttl_ms = tonumber(ARGV[1]) or 90000
local expire_ms = now_ms + ttl_ms
local renewed = 0
local i = 2
while i <= #ARGV do
  local key_idx = tonumber(ARGV[i])
  local req_id = ARGV[i + 1]
  if key_idx ~= nil and req_id ~= nil then
    renewed = renewed + redis.call('ZADD', KEYS[key_idx], 'XX', 'CH', expire_ms, req_id)
  end
  i = i + 2
end
return renewed
