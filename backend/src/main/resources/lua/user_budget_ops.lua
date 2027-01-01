-- user_budget_ops.lua (micro-USD integer accounting; 1 USD = 1,000,000 micro-USD)
-- KEYS[1] = shoebill:user_budget:{userId}
-- KEYS[2] = shoebill:user_budget:res:{reservationId}   (optional except reserve/release)
-- KEYS[3] = shoebill:user_budget:settle:{settlementKey} (optional except settle)
-- ARGV[1] = mode (reset | check | reserve | release | settle)
-- ARGV[2] = limit_micro (-1 = unlimited)
-- ARGV[3] = period_ms (0 = no fixed window reset)
-- ARGV[4] = init_start_ms
-- ARGV[5] = init_used_micro
-- ARGV[6] = amount_micro (estimated cost for check/reserve; actual cost for settle)
-- ARGV[7] = expected_window_start_ms (for cross-window protection in settle; 0 if unknown)
-- ARGV[8] = ttl_sec (retention for reservation and settlement keys, default 604800)
-- Return array:
-- [1] ok (1 or 0)
-- [2] limit_micro
-- [3] used_micro
-- [4] reserved_micro
-- [5] available_micro (-1 if unlimited)
-- [6] window_start_ms
-- [7] reset_ms (-1 if no periodic reset)
-- [8] overage_micro
-- [9] paused_for_overage (0 or 1)
-- [10] status_code (1=OK, 2=IDEMPOTENT_REPLAY, 3=PAUSED_OVERAGE, 4=INSUFFICIENT_BUDGET, 5=CROSS_WINDOW_NO_DEDUCT, 9=CONFLICT_AMOUNT)

local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local mode = ARGV[1]
local limit_micro = tonumber(ARGV[2]) or -1
local period_ms = tonumber(ARGV[3]) or 0
local init_start = tonumber(ARGV[4]) or now_ms
local init_used = tonumber(ARGV[5]) or 0
local amount_micro = math.max(0, math.floor(tonumber(ARGV[6]) or 0))
local expected_win_ms = tonumber(ARGV[7]) or 0
local ttl_sec = math.max(60, math.floor(tonumber(ARGV[8]) or 604800))

local res_key = KEYS[2] or ''
local settle_key = KEYS[3] or ''

local function read_hash()
  local h = redis.call('HMGET', KEYS[1],
    'window_start_ms', 'quota_limit_micro', 'period_ms',
    'quota_used_micro', 'quota_reserved_micro', 'overage_micro', 'paused_for_overage')
  return tonumber(h[1] or '') or init_start,
         tonumber(h[2] or '') or limit_micro,
         tonumber(h[3] or '') or period_ms,
         tonumber(h[4] or '') or 0,
         tonumber(h[5] or '') or 0,
         tonumber(h[6] or '') or 0,
         tonumber(h[7] or '') or 0
end

local function calc_avail(lim, used, reserved)
  if lim == -1 then
    return -1
  end
  return math.max(0, lim - used - reserved)
end

local function calc_reset(start_ms, p_ms)
  if p_ms > 0 then
    return start_ms + p_ms
  end
  return -1
end

local function persist_hash(start_ms, lim, p_ms, used, reserved, overage, paused)
  redis.call('HMSET', KEYS[1],
    'window_start_ms', string.format('%.0f', start_ms),
    'quota_limit_micro', string.format('%.0f', lim),
    'period_ms', string.format('%.0f', p_ms),
    'quota_used_micro', string.format('%.0f', used),
    'quota_reserved_micro', string.format('%.0f', reserved),
    'overage_micro', string.format('%.0f', overage),
    'paused_for_overage', string.format('%.0f', paused),
    'updated_ms', string.format('%.0f', now_ms)
  )
  redis.call('PERSIST', KEYS[1])
end

if redis.call('EXISTS', KEYS[1]) == 0 or mode == 'reset' then
  local start_ms = init_start
  local used = init_used
  local reserved = 0
  local overage = 0
  local paused = 0
  if mode == 'reset' and limit_micro ~= -1 and used > limit_micro then
    overage = used - limit_micro
    paused = 1
  end
  persist_hash(start_ms, limit_micro, period_ms, used, reserved, overage, paused)
  if mode == 'reset' then
    local avail = calc_avail(limit_micro, used, reserved)
    return { 1, limit_micro, math.floor(used), 0, math.floor(avail), math.floor(start_ms), math.floor(calc_reset(start_ms, period_ms)), math.floor(overage), paused, 1 }
  end
end

local start_ms, cur_limit, cur_period, used, reserved, overage, paused = read_hash()
if period_ms >= 0 then cur_period = period_ms end
cur_limit = limit_micro
if cur_limit == -1 then
  overage = 0
  paused = 0
elseif used <= cur_limit then
  overage = 0
  paused = 0
end

if cur_period > 0 and now_ms >= start_ms + cur_period then
  local k = math.floor((now_ms - start_ms) / cur_period)
  start_ms = start_ms + k * cur_period
  used = 0
  overage = 0
  paused = 0
end

local avail = calc_avail(cur_limit, used, reserved)
local reset_ms = calc_reset(start_ms, cur_period)

if mode == 'check' then
  persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
  if paused == 1 and cur_limit ~= -1 then
    return { 0, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(start_ms), math.floor(reset_ms), math.floor(overage), paused, 3 }
  end
  local ok_flag = 0
  if cur_limit == -1 then
    ok_flag = 1
  elseif amount_micro > 0 then
    ok_flag = (avail >= amount_micro) and 1 or 0
  else
    ok_flag = (avail > 0) and 1 or 0
  end
  local code = ok_flag == 1 and 1 or 4
  return { ok_flag, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(start_ms), math.floor(reset_ms), math.floor(overage), paused, code }
end

if mode == 'reserve' then
  if res_key ~= '' and redis.call('EXISTS', res_key) == 1 then
    local rh = redis.call('HMGET', res_key, 'status', 'window_start_ms')
    local st = rh[1] or ''
    local rwin = tonumber(rh[2] or '') or start_ms
    persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
    local ok_replay = (st == 'RESERVED') and 1 or 0
    return { ok_replay, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(rwin), math.floor(reset_ms), math.floor(overage), paused, 2 }
  end
  if paused == 1 and cur_limit ~= -1 then
    persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
    return { 0, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(start_ms), math.floor(reset_ms), math.floor(overage), paused, 3 }
  end
  if cur_limit ~= -1 and (avail < amount_micro or (amount_micro == 0 and avail <= 0)) then
    persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
    return { 0, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(start_ms), math.floor(reset_ms), math.floor(overage), paused, 4 }
  end
  if amount_micro > 0 then
    reserved = reserved + amount_micro
  end
  persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
  if res_key ~= '' then
    redis.call('HMSET', res_key,
      'window_start_ms', string.format('%.0f', start_ms),
      'reserved_micro', string.format('%.0f', amount_micro),
      'status', 'RESERVED',
      'created_ms', string.format('%.0f', now_ms)
    )
    redis.call('EXPIRE', res_key, ttl_sec)
  end
  avail = calc_avail(cur_limit, used, reserved)
  return { 1, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(start_ms), math.floor(reset_ms), math.floor(overage), paused, 1 }
end

if mode == 'release' then
  if res_key ~= '' and redis.call('EXISTS', res_key) == 1 then
    local rh = redis.call('HMGET', res_key, 'status', 'reserved_micro')
    if (rh[1] or '') == 'RESERVED' then
      local rel_amt = tonumber(rh[2] or '') or 0
      reserved = math.max(0, reserved - rel_amt)
      redis.call('HMSET', res_key, 'status', 'RELEASED', 'updated_ms', string.format('%.0f', now_ms))
      redis.call('EXPIRE', res_key, ttl_sec)
      persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
      avail = calc_avail(cur_limit, used, reserved)
      return { 1, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(start_ms), math.floor(reset_ms), math.floor(overage), paused, 1 }
    end
  end
  persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
  return { 1, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(start_ms), math.floor(reset_ms), math.floor(overage), paused, 2 }
end

-- mode == 'settle'
if settle_key ~= '' and redis.call('EXISTS', settle_key) == 1 then
  local sh = redis.call('HMGET', settle_key, 'actual_micro', 'overage_micro', 'paused', 'window_start_ms', 'status_code')
  local prev_amt = tonumber(sh[1] or '') or 0
  if prev_amt ~= amount_micro then
    persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
    return { 0, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(start_ms), math.floor(reset_ms), math.floor(overage), paused, 9 }
  end
  local prev_win = tonumber(sh[4] or '') or start_ms
  persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
  return { 1, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(prev_win), math.floor(reset_ms), math.floor(overage), paused, 2 }
end

local res_win_ms = expected_win_ms
if res_key ~= '' and redis.call('EXISTS', res_key) == 1 then
  local rh = redis.call('HMGET', res_key, 'status', 'reserved_micro', 'window_start_ms')
  if (rh[1] or '') == 'RESERVED' then
    local rel_amt = tonumber(rh[2] or '') or 0
    reserved = math.max(0, reserved - rel_amt)
    res_win_ms = tonumber(rh[3] or '') or res_win_ms
    redis.call('HMSET', res_key, 'status', 'SETTLED', 'updated_ms', string.format('%.0f', now_ms))
    redis.call('EXPIRE', res_key, ttl_sec)
  end
end

-- Cross-window protection: never charge the new window for a reservation from an older window
if res_win_ms > 0 and res_win_ms < start_ms then
  persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
  avail = calc_avail(cur_limit, used, reserved)
  if settle_key ~= '' then
    redis.call('HMSET', settle_key,
      'actual_micro', string.format('%.0f', amount_micro),
      'overage_micro', '0',
      'paused', string.format('%.0f', paused),
      'window_start_ms', string.format('%.0f', res_win_ms),
      'status_code', '5'
    )
    redis.call('EXPIRE', settle_key, ttl_sec)
  end
  return { 1, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(res_win_ms), math.floor(reset_ms), math.floor(overage), paused, 5 }
end

used = used + amount_micro
if cur_limit ~= -1 and used > cur_limit then
  overage = used - cur_limit
  paused = 1
end
persist_hash(start_ms, cur_limit, cur_period, used, reserved, overage, paused)
avail = calc_avail(cur_limit, used, reserved)
if settle_key ~= '' then
  redis.call('HMSET', settle_key,
    'actual_micro', string.format('%.0f', amount_micro),
    'overage_micro', string.format('%.0f', overage),
    'paused', string.format('%.0f', paused),
    'window_start_ms', string.format('%.0f', start_ms),
    'status_code', '1'
  )
  redis.call('EXPIRE', settle_key, ttl_sec)
end
return { 1, cur_limit, math.floor(used), math.floor(reserved), math.floor(avail), math.floor(start_ms), math.floor(reset_ms), math.floor(overage), paused, 1 }
