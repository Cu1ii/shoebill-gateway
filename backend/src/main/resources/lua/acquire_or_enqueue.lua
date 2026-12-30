-- acquire_or_enqueue.lua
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
local user_id = ARGV[2]
local group_id = ARGV[3]
local model_id = ARGV[4]
local est_tokens = tonumber(ARGV[5])
local user_conc_limit = tonumber(ARGV[6])
local total_conc = tonumber(ARGV[7])
local group_pct = tonumber(ARGV[8])
local group_rpm = tonumber(ARGV[9])
local group_tpm = tonumber(ARGV[10])
local user_queue_limit = tonumber(ARGV[11])
local max_wait_sec = tonumber(ARGV[12])
local ingress_url = ARGV[13]

-- 1. 清理过期并发租约与过期排队记录（score = deadline_ms + 5000 已过宽限期）
redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', now_ms)
redis.call('ZREMRANGEBYSCORE', KEYS[2], '-inf', now_ms)
redis.call('ZREMRANGEBYSCORE', KEYS[3], '-inf', now_ms)
redis.call('ZREMRANGEBYSCORE', KEYS[4], '-inf', now_ms)

-- 2. 检查预留锁（过期顺手 DEL）
local rh = redis.call('HMGET', KEYS[5], 'holder_req_id', 'expire_at_ms')
local r_holder = rh[1]
local r_exp = tonumber(rh[2] or '')
if r_holder == false or r_exp == nil or r_exp <= now_ms then
  redis.call('DEL', KEYS[5])
  r_holder = nil
end

-- 3. 组实时有效并发
local factor = current_factor(KEYS[8], now_ms)
local eff_model_conc = math.max(1, math.floor(total_conc * factor))
local eff_group_conc = math.max(1, math.ceil(eff_model_conc * group_pct / 100.0))

-- 4. 单次预估超整分钟 TPM：连排队的资格都没有，直接拒
if group_tpm > 0 and est_tokens > group_tpm then
  return { 'REJECT_SINGLE_OVER_TPM', 'single_request_over_tpm', 0, 'group_tpm_full' }
end

local user_conc = redis.call('ZCARD', KEYS[1])
local group_conc = redis.call('ZCARD', KEYS[2])
local pub_count = redis.call('ZCARD', KEYS[4])
local user_wait_count = redis.call('ZCARD', KEYS[3])

-- 5. 直连候选：无预留锁、无公共排队者、自己也没在排队
local fail_reason = nil
local is_public_cause = false
if r_holder ~= nil or pub_count > 0 or user_wait_count > 0 then
  if user_wait_count > 0 then
    fail_reason = 'user_already_queued'
  else
    fail_reason = 'instance_public_queued'
  end
  is_public_cause = true
else
  -- 严格按「单用户并发 -> 组并发 -> GCRA RPM -> 连续 TPM」顺序判定
  if user_conc >= user_conc_limit then
    fail_reason = 'user_concurrency_limit'
    is_public_cause = false
  elseif group_conc >= eff_group_conc then
    fail_reason = 'group_concurrency_full'
    is_public_cause = true
  else
    local rpm_ok = true
    local interval_us = 0
    local tat_us = now_us
    local sched_us = now_us
    if group_rpm > 0 then
      interval_us = 60000000.0 / group_rpm
      local cur_tat = tonumber(redis.call('GET', KEYS[6]) or '') or now_us
      tat_us = cur_tat
      sched_us = math.max(tat_us, now_us)
      if sched_us > now_us then
        rpm_ok = false
      end
    end
    if not rpm_ok then
      fail_reason = 'group_rpm_full'
      is_public_cause = true
    else
      local tpm_ok = true
      local tpm_tokens = group_tpm
      if group_tpm > 0 then
        tpm_tokens = refill_tpm(KEYS[7], now_ms, group_tpm)
        -- 固化已流逝时间的自然回填，不预扣
        redis.call('HSET', KEYS[7], 'tokens', string.format('%.6f', tpm_tokens),
                   'last_refill_ms', string.format('%.0f', now_ms))
        if tpm_tokens < est_tokens then
          tpm_ok = false
        end
      end
      if not tpm_ok then
        fail_reason = 'group_tpm_full'
        is_public_cause = true
      else
        -- 全部满足：原子落写直连副作用
        local expire_ms = now_ms + 90000
        redis.call('ZADD', KEYS[1], expire_ms, req_id)
        redis.call('ZADD', KEYS[2], expire_ms, req_id)
        if group_rpm > 0 then
          redis.call('SET', KEYS[6], string.format('%.0f', math.floor(sched_us + interval_us)), 'PX', 120000)
        end
        if group_tpm > 0 then
          redis.call('HSET', KEYS[7], 'tokens', string.format('%.6f', tpm_tokens - est_tokens),
                     'last_refill_ms', string.format('%.0f', now_ms))
        end
        return { 'DIRECT_GRANTED', 'none', 0, eff_group_conc }
      end
    end
  end
end

-- 6. 需要入队：先查全局单用户排队上限
if user_wait_count >= user_queue_limit then
  return { 'REJECT_QUEUE_FULL', 'user_queue_full', 0, fail_reason }
end

local deadline_ms = now_ms + max_wait_sec * 1000
local z_score = deadline_ms + 5000
local ticket_ttl_sec = math.ceil(max_wait_sec) + 120
redis.call('HMSET', KEYS[9],
  'state', 'WAITING',
  'user_id', user_id,
  'group_id', group_id,
  'model_id', model_id,
  'est_tokens', string.format('%.0f', est_tokens),
  'enqueued_at_ms', string.format('%.0f', now_ms),
  'deadline_ms', string.format('%.0f', deadline_ms),
  'ingress_url', ingress_url
)
redis.call('EXPIRE', KEYS[9], ticket_ttl_sec)
redis.call('ZADD', KEYS[3], z_score, req_id)
if is_public_cause then
  redis.call('ZADD', KEYS[4], z_score, req_id)
end
return { 'ENQUEUED', fail_reason, 0, eff_group_conc }
