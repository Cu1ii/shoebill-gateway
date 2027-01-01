-- supplier_balance_ops.lua (micro-USD integer accounting; -1 = unlimited balance)
-- KEYS[1] = shoebill:supplier:bal:{balanceScopeCode}
-- KEYS[2] = shoebill:supplier:res:{reservationId}       (for reserve/release/settle)
-- KEYS[3] = shoebill:supplier:settle:{settlementKey}    (for settle/topup/sub_usage idempotency)
-- KEYS[4] = shoebill:supplier:changelog                 (Hash: settlementKey -> JSON payload)
-- ARGV[1] = mode (init | set_balance | topup | check | reserve | release | settle | sub_usage | clear_pause)
-- ARGV[2] = init_balance_micro (-1 = unlimited)
-- ARGV[3] = amount_micro
-- ARGV[4] = settlement_key
-- ARGV[5] = changelog_meta_json_prefix (e.g. '{"settlementKey":"...","providerId":1,...' without trailing '}')
-- ARGV[6] = ttl_sec (default 604800 = 7 days)
-- Return array:
-- [1] ok (1 or 0)
-- [2] balance_micro (-1 if unlimited)
-- [3] reserved_micro
-- [4] available_micro (-1 if unlimited)
-- [5] overage_micro
-- [6] paused (0 or 1)
-- [7] seq
-- [8] status_code (1=OK, 2=IDEMPOTENT_REPLAY, 3=PAUSED, 4=EXHAUSTED, 5=ESTIMATE_EXCEEDS_AVAILABLE, 6=NOT_INITIALIZED, 9=CONFLICT_AMOUNT)

local t = redis.call('TIME')
local now_ms = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local mode = ARGV[1]
local init_bal = tonumber(ARGV[2]) or -1
local amount_micro = math.max(0, math.floor(tonumber(ARGV[3]) or 0))
local settlement_key = ARGV[4] or ''
local meta_prefix = ARGV[5] or ''
local ttl_sec = math.max(60, math.floor(tonumber(ARGV[6]) or 604800))

local res_key = KEYS[2] or ''
local settle_key = KEYS[3] or ''
local changelog_key = KEYS[4] or ''

local function read_bal()
  local h = redis.call('HMGET', KEYS[1], 'balance_micro', 'reserved_micro', 'overage_micro', 'paused', 'seq')
  return tonumber(h[1] or '') or init_bal,
         tonumber(h[2] or '') or 0,
         tonumber(h[3] or '') or 0,
         tonumber(h[4] or '') or 0,
         tonumber(h[5] or '') or 0
end

local function calc_avail(bal, reserved)
  if bal == -1 then
    return -1
  end
  return math.max(0, bal - reserved)
end

local function persist_bal(bal, reserved, overage, paused, seq)
  redis.call('HMSET', KEYS[1],
    'balance_micro', string.format('%.0f', bal),
    'reserved_micro', string.format('%.0f', reserved),
    'overage_micro', string.format('%.0f', overage),
    'paused', string.format('%.0f', paused),
    'seq', string.format('%.0f', seq),
    'updated_ms', string.format('%.0f', now_ms)
  )
  redis.call('PERSIST', KEYS[1])
end

local function emit_changelog(delta_micro, bal_after, overage_after, seq)
  if changelog_key ~= '' and settlement_key ~= '' and meta_prefix ~= '' then
    local payload = meta_prefix
      .. ',"deltaMicro":' .. string.format('%.0f', delta_micro)
      .. ',"balanceAfterMicro":' .. string.format('%.0f', bal_after)
      .. ',"overageMicro":' .. string.format('%.0f', overage_after)
      .. ',"ledgerSeq":' .. string.format('%.0f', seq)
      .. ',"tsMs":' .. string.format('%.0f', now_ms)
      .. '}'
    redis.call('HSET', changelog_key, settlement_key, payload)
  end
end

if redis.call('EXISTS', KEYS[1]) == 0 then
  if mode == 'init' or mode == 'set_balance' or mode == 'check' or mode == 'reserve' or mode == 'sub_usage' then
    persist_bal(init_bal, 0, 0, 0, 0)
    if mode == 'init' then
      local av = calc_avail(init_bal, 0)
      return { 1, init_bal, 0, math.floor(av), 0, 0, 0, 1 }
    end
  else
    persist_bal(init_bal, 0, 0, 0, 0)
  end
end

local bal, reserved, overage, paused, seq = read_bal()

if mode == 'init' then
  if init_bal == -1 then
    bal = -1
    paused = 0
    overage = 0
    persist_bal(bal, reserved, overage, paused, seq)
  end
  local av = calc_avail(bal, reserved)
  return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 1 }
end

if mode == 'set_balance' then
  bal = init_bal
  overage = 0
  paused = 0
  seq = seq + 1
  persist_bal(bal, reserved, overage, paused, seq)
  emit_changelog(0, bal, overage, seq)
  local av = calc_avail(bal, reserved)
  return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 1 }
end

if mode == 'topup' then
  if settle_key ~= '' and redis.call('EXISTS', settle_key) == 1 then
    local av = calc_avail(bal, reserved)
    return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 2 }
  end
  if bal == -1 then
    bal = amount_micro
  else
    local effective = amount_micro
    if overage > 0 then
      if effective >= overage then
        effective = effective - overage
        overage = 0
        paused = 0
      else
        overage = overage - effective
        effective = 0
      end
    end
    bal = bal + effective
    if overage == 0 then
      paused = 0
    end
  end
  seq = seq + 1
  persist_bal(bal, reserved, overage, paused, seq)
  if settle_key ~= '' then
    redis.call('HMSET', settle_key, 'actual_micro', string.format('%.0f', amount_micro), 'seq', string.format('%.0f', seq))
    redis.call('EXPIRE', settle_key, ttl_sec)
  end
  emit_changelog(amount_micro, bal, overage, seq)
  local av = calc_avail(bal, reserved)
  return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 1 }
end

if mode == 'clear_pause' then
  paused = 0
  persist_bal(bal, reserved, overage, paused, seq)
  local av = calc_avail(bal, reserved)
  return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 1 }
end

if mode == 'check' then
  local av = calc_avail(bal, reserved)
  if paused == 1 then
    return { 0, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 3 }
  end
  if bal == -1 then
    return { 1, -1, math.floor(reserved), -1, math.floor(overage), paused, math.floor(seq), 1 }
  end
  if av <= 0 then
    return { 0, bal, math.floor(reserved), 0, math.floor(overage), paused, math.floor(seq), 4 }
  end
  if amount_micro > 0 and av < amount_micro then
    return { 0, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 5 }
  end
  return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 1 }
end

if mode == 'reserve' then
  local av = calc_avail(bal, reserved)
  if res_key ~= '' and redis.call('EXISTS', res_key) == 1 then
    local rh = redis.call('HMGET', res_key, 'status')
    local ok_rep = ((rh[1] or '') == 'RESERVED') and 1 or 0
    return { ok_rep, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 2 }
  end
  if paused == 1 then
    return { 0, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 3 }
  end
  if bal ~= -1 then
    if av <= 0 then
      return { 0, bal, math.floor(reserved), 0, math.floor(overage), paused, math.floor(seq), 4 }
    end
    if amount_micro > 0 and av < amount_micro then
      return { 0, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 5 }
    end
    if amount_micro > 0 then
      reserved = reserved + amount_micro
    end
    persist_bal(bal, reserved, overage, paused, seq)
  end
  if res_key ~= '' then
    redis.call('HMSET', res_key,
      'reserved_micro', string.format('%.0f', (bal == -1) and 0 or amount_micro),
      'status', 'RESERVED',
      'created_ms', string.format('%.0f', now_ms)
    )
    redis.call('EXPIRE', res_key, ttl_sec)
  end
  av = calc_avail(bal, reserved)
  return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 1 }
end

if mode == 'release' then
  if res_key ~= '' and redis.call('EXISTS', res_key) == 1 then
    local rh = redis.call('HMGET', res_key, 'status', 'reserved_micro')
    if (rh[1] or '') == 'RESERVED' then
      local rel_amt = tonumber(rh[2] or '') or 0
      reserved = math.max(0, reserved - rel_amt)
      redis.call('HMSET', res_key, 'status', 'RELEASED', 'updated_ms', string.format('%.0f', now_ms))
      redis.call('EXPIRE', res_key, ttl_sec)
      persist_bal(bal, reserved, overage, paused, seq)
      local av = calc_avail(bal, reserved)
      return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 1 }
    end
  end
  local av = calc_avail(bal, reserved)
  return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 2 }
end

if mode == 'sub_usage' then
  if settle_key ~= '' and redis.call('EXISTS', settle_key) == 1 then
    local sh = redis.call('HMGET', settle_key, 'actual_micro', 'seq')
    local prev_amt = tonumber(sh[1] or '') or 0
    if prev_amt ~= amount_micro then
      return { 0, bal, math.floor(reserved), math.floor(calc_avail(bal, reserved)), math.floor(overage), paused, math.floor(seq), 9 }
    end
    return { 1, bal, math.floor(reserved), math.floor(calc_avail(bal, reserved)), math.floor(overage), paused, math.floor(tonumber(sh[2] or '') or seq), 2 }
  end
  seq = seq + 1
  persist_bal(bal, reserved, overage, paused, seq)
  if settle_key ~= '' then
    redis.call('HMSET', settle_key, 'actual_micro', string.format('%.0f', amount_micro), 'seq', string.format('%.0f', seq))
    redis.call('EXPIRE', settle_key, ttl_sec)
  end
  emit_changelog(0, bal, overage, seq)
  return { 1, bal, math.floor(reserved), math.floor(calc_avail(bal, reserved)), math.floor(overage), paused, math.floor(seq), 1 }
end

-- mode == 'settle'
if settle_key ~= '' and redis.call('EXISTS', settle_key) == 1 then
  local sh = redis.call('HMGET', settle_key, 'actual_micro', 'overage_micro', 'paused', 'seq', 'balance_after_micro')
  local prev_amt = tonumber(sh[1] or '') or 0
  if prev_amt ~= amount_micro then
    local av = calc_avail(bal, reserved)
    return { 0, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 9 }
  end
  local p_bal = tonumber(sh[5] or '') or bal
  local p_over = tonumber(sh[2] or '') or overage
  local p_paused = tonumber(sh[3] or '') or paused
  local p_seq = tonumber(sh[4] or '') or seq
  local av = calc_avail(bal, reserved)
  return { 1, p_bal, math.floor(reserved), math.floor(av), math.floor(p_over), p_paused, math.floor(p_seq), 2 }
end

if res_key ~= '' and redis.call('EXISTS', res_key) == 1 then
  local rh = redis.call('HMGET', res_key, 'status', 'reserved_micro')
  if (rh[1] or '') == 'RESERVED' then
    local rel_amt = tonumber(rh[2] or '') or 0
    reserved = math.max(0, reserved - rel_amt)
    redis.call('HMSET', res_key, 'status', 'SETTLED', 'updated_ms', string.format('%.0f', now_ms))
    redis.call('EXPIRE', res_key, ttl_sec)
  end
end

local delta_micro = 0
if bal ~= -1 then
  local new_bal = bal - amount_micro
  if new_bal < 0 then
    local added_overage = -new_bal
    overage = overage + added_overage
    delta_micro = -bal
    bal = 0
    paused = 1
  else
    delta_micro = -amount_micro
    bal = new_bal
  end
end

seq = seq + 1
persist_bal(bal, reserved, overage, paused, seq)
if settle_key ~= '' then
  redis.call('HMSET', settle_key,
    'actual_micro', string.format('%.0f', amount_micro),
    'overage_micro', string.format('%.0f', overage),
    'paused', string.format('%.0f', paused),
    'seq', string.format('%.0f', seq),
    'balance_after_micro', string.format('%.0f', bal)
  )
  redis.call('EXPIRE', settle_key, ttl_sec)
end
emit_changelog(delta_micro, bal, overage, seq)
local av = calc_avail(bal, reserved)
return { 1, bal, math.floor(reserved), math.floor(av), math.floor(overage), paused, math.floor(seq), 1 }
