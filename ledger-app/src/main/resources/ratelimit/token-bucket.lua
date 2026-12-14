-- Takes one token from the bucket KEYS[1], as one atomic step: the same algorithm as TokenBucket.java.
-- ARGV[1]: capacity (the burst), ARGV[2]: tokens added per second.
-- The time is Redis's own, so every api instance sees the same clock.
-- Returns {allowed (0 or 1), whole tokens left, microseconds until the next token, microseconds until full}.
local capacity = tonumber(ARGV[1])
local rate = tonumber(ARGV[2])
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000000 + tonumber(time[2])

local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'at')
local tokens = tonumber(bucket[1])
local at = tonumber(bucket[2])
if tokens == nil or at == nil then
  tokens = capacity
  at = now
end
if now > at then
  tokens = math.min(capacity, tokens + (now - at) * rate / 1000000)
  at = now
end

local allowed = 0
local retry_after = 0
if tokens >= 1 then
  tokens = tokens - 1
  allowed = 1
else
  retry_after = math.ceil((1 - tokens) * 1000000 / rate)
end
local until_full = math.ceil((capacity - tokens) * 1000000 / rate)

-- Written in full: tostring would round the time to 14 digits.
redis.call('HSET', KEYS[1], 'tokens', string.format('%.17g', tokens), 'at', string.format('%d', at))
-- A bucket left alone is full again after until_full; an expired bucket starts full, so nothing is lost by
-- forgetting it then. Every bucket has a TTL.
redis.call('PEXPIRE', KEYS[1], math.ceil(until_full / 1000) + 1000)
return {allowed, math.floor(tokens), retry_after, until_full}
