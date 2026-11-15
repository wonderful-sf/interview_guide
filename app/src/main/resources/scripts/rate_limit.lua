-- 每个维度一个有序集合：分数为请求时间，成员为请求UUID。
-- ARGV: UUID, count1, intervalMs1, count2, intervalMs2 ...
-- 使用 Redis 时间，避免应用实例的时钟偏差。
local time = redis.call('TIME')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

-- 任一规则不通过，不写入任何维度，避免错误消耗其他维度额度。
for i, key in ipairs(KEYS) do
    local count = tonumber(ARGV[i * 2])
    local interval = tonumber(ARGV[i * 2 + 1])
    local used = redis.call('ZCOUNT', key, '(' .. (now - interval), '+inf')
    if used >= count then return -i end
end

for i, key in ipairs(KEYS) do
    local interval = tonumber(ARGV[i * 2 + 1])
    redis.call('ZREMRANGEBYSCORE', key, '-inf', now - interval)
    redis.call('ZADD', key, now, ARGV[1])
    redis.call('PEXPIRE', key, interval)
end
return 1
