-- grant_queued.lua
local function current_factor(key, now_ms)
  local d = redis.call('HMGET', key, 'anchor_factor', 'last_429_ms')
  local anchor = tonumber(d[1] or '') or 1.0
  local last429 = tonumber(d[2] or '') or 0
  local f = anchor
  local quiet = now_ms - last429
  if last429 > 0 and quiet > 60000 then
    f = math.min(1.0, anchor + 0.1 * (quiet - 60000) / 60000.0)
  end
  return f
end

local function refill_tpm(key, now_ms, group_tpm)
  if group_tpm <= 0 then return 0 end
  local h = redis.call('HMGET', key, 'tokens', 'last_refill_ms')
  local tokens = tonumber(h[1] or '')
  local last_ms = tonumber(h[2] or '')
  if tokens == nil or last_ms == nil then
    return group_tpm
  end
  local elapsed = math.max(0, now_ms - last_ms)
  return math.min(group_tpm, tokens + elapsed * group_tpm / 60000.0)
end

local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
local now_us = now_ms * 1000
local req_id = ARGV[1]
local user_conc_limit = tonumber(ARGV[2])
local total_conc = tonumber(ARGV[3])
local group_pct = tonumber(ARGV[4])
local group_rpm = tonumber(ARGV[5])
local group_tpm = tonumber(ARGV[6])
local starvation_ms = tonumber(ARGV[7])
local handoff_lease_ms = tonumber(ARGV[8])

local th = redis.call('HMGET', KEYS[1], 'state', 'enqueued_at_ms', 'deadline_ms', 'est_tokens', 'ingress_url')
local state = th[1]

-- 1. 幂等清理：票据不存在或已不是 WAITING
if state ~= 'WAITING' then
  redis.call('ZREM', KEYS[4], req_id)
  redis.call('ZREM', KEYS[5], req_id)
  local cur_holder = redis.call('HGET', KEYS[6], 'holder_req_id')
  if cur_holder == req_id then
    redis.call('DEL', KEYS[6])
  end
  return { 'DROP_ACK', '', 0, 0 }
end

local enqueued_at_ms = tonumber(th[2] or '0')
local deadline_ms = tonumber(th[3] or '0')
local est_tokens = tonumber(th[4] or '0')
local ingress_url = th[5] or ''

-- 2. 排队超时原子作废
if now_ms >= deadline_ms then
  redis.call('HSET', KEYS[1], 'state', 'TIMED_OUT')
  redis.call('ZREM', KEYS[4], req_id)
  redis.call('ZREM', KEYS[5], req_id)
  local cur_holder = redis.call('HGET', KEYS[6], 'holder_req_id')
  if cur_holder == req_id then
    redis.call('DEL', KEYS[6])
  end
  return { 'EXPIRED_ACK', '', 0, 0 }
end

-- 3. 清理过期并发租约后，【先查单用户并发】（在个人并发检查前绝不触碰组级预留锁）
redis.call('ZREMRANGEBYSCORE', KEYS[2], '-inf', now_ms)
redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', now_ms)
local u_conc = redis.call('ZCARD', KEYS[2])
if u_conc >= user_conc_limit then
  return { 'SUSPEND_USER_CONC', 'user_concurrency_limit', 300, 0 }
end

-- 4. 检查策略 A 饥饿预留锁
local rh = redis.call('HMGET', KEYS[6], 'holder_req_id', 'expire_at_ms')
local holder = rh[1]
local hexp = tonumber(rh[2] or '')
if holder == false or hexp == nil or hexp <= now_ms then
  redis.call('DEL', KEYS[6])
  holder = nil
end
if holder ~= nil and holder ~= req_id then
  return { 'SUSPEND_RESERVED', holder, 200, 0 }
elseif holder == req_id then
  local next_exp = now_ms + 3000
  redis.call('HSET', KEYS[6], 'expire_at_ms', string.format('%.0f', next_exp))
  redis.call('PEXPIRE', KEYS[6], 3000)
end

-- 5. 组公共容量三项检查（全过之前绝不扣减）
local factor = current_factor(KEYS[9], now_ms)
local eff_model_conc = math.max(1, math.floor(total_conc * factor))
local eff_group_conc = math.max(1, math.ceil(eff_model_conc * group_pct / 100.0))
local g_conc = redis.call('ZCARD', KEYS[3])
local group_fail = nil
local interval_us = 0
local sched_us = now_us
local tpm_tokens = group_tpm

if g_conc >= eff_group_conc then
  group_fail = 'group_concurrency_full'
else
  if group_rpm > 0 then
    interval_us = 60000000.0 / group_rpm
    local tat_us = tonumber(redis.call('GET', KEYS[7]) or '') or now_us
    sched_us = math.max(tat_us, now_us)
    if sched_us > now_us then
      group_fail = 'group_rpm_full'
    end
  end
  if group_fail == nil and group_tpm > 0 then
    tpm_tokens = refill_tpm(KEYS[8], now_ms, group_tpm)
    redis.call('HSET', KEYS[8], 'tokens', string.format('%.6f', tpm_tokens),
               'last_refill_ms', string.format('%.0f', now_ms))
    if tpm_tokens < est_tokens then
      group_fail = 'group_tpm_full'
    end
  end
end

-- 6. 组容量不足：尝试策略 A 饥饿保护，否则普通短挂起
if group_fail ~= nil then
  local z_score = deadline_ms + 5000
  redis.call('ZADD', KEYS[5], z_score, req_id)
  if (now_ms - enqueued_at_ms) >= starvation_ms and holder == nil then
    local next_exp = now_ms + 3000
    redis.call('HMSET', KEYS[6],
      'holder_req_id', req_id,
      'expire_at_ms', string.format('%.0f', next_exp)
    )
    redis.call('PEXPIRE', KEYS[6], 3000)
    return { 'SUSPEND_GROUP_CAP', group_fail, 100, 1 }
  end
  if holder == req_id then
    return { 'SUSPEND_GROUP_CAP', group_fail, 100, 1 }
  end
  return { 'SUSPEND_GROUP_CAP', group_fail, 250, 0 }
end

-- 7. 全过：原子写 GRANTED + 15s 交接短租约 + 推进 GCRA + 预扣 TPM
local handoff_expire = now_ms + handoff_lease_ms
redis.call('HSET', KEYS[1],
  'state', 'GRANTED',
  'granted_at_ms', string.format('%.0f', now_ms)
)
redis.call('ZREM', KEYS[4], req_id)
redis.call('ZREM', KEYS[5], req_id)
if holder == req_id then
  redis.call('DEL', KEYS[6])
end
redis.call('ZADD', KEYS[2], handoff_expire, req_id)
redis.call('ZADD', KEYS[3], handoff_expire, req_id)
if group_rpm > 0 then
  redis.call('SET', KEYS[7], string.format('%.0f', math.floor(sched_us + interval_us)), 'PX', 120000)
end
if group_tpm > 0 then
  redis.call('HSET', KEYS[8], 'tokens', string.format('%.6f', tpm_tokens - est_tokens),
             'last_refill_ms', string.format('%.0f', now_ms))
end
return { 'GRANTED', ingress_url, math.floor(now_ms), handoff_lease_ms }
