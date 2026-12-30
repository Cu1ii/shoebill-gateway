-- cancel_ticket.lua
local req_id = ARGV[1]
local target_state = ARGV[2]
if target_state ~= 'CANCELLED' and target_state ~= 'TIMED_OUT' then
  target_state = 'CANCELLED'
end
local state = redis.call('HGET', KEYS[1], 'state')
if state == 'WAITING' then
  redis.call('HSET', KEYS[1], 'state', target_state)
  redis.call('ZREM', KEYS[2], req_id)
  redis.call('ZREM', KEYS[3], req_id)
  local holder = redis.call('HGET', KEYS[4], 'holder_req_id')
  if holder == req_id then
    redis.call('DEL', KEYS[4])
  end
  return { 'CANCELLED_IN_QUEUE', target_state }
end
-- 票据已不存在时也幂等清一下可能残留的 ZSET 成员，但不碰并发租约
if state == false then
  redis.call('ZREM', KEYS[2], req_id)
  redis.call('ZREM', KEYS[3], req_id)
  return { 'ALREADY_GRANTED', 'MISSING' }
end
return { 'ALREADY_GRANTED', tostring(state) }
