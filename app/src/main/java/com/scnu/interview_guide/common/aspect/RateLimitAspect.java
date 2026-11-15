package com.scnu.interview_guide.common.aspect;

import com.scnu.interview_guide.common.annotation.RateLimit;
import com.scnu.interview_guide.common.config.RateLimitProperties;
import com.scnu.interview_guide.common.exception.RateLimitExceededException;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import org.springframework.util.DigestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 原子检查方法上的所有限流规则，拒绝时不进入业务方法。 */
@Aspect
@Component
@RequiredArgsConstructor
public class RateLimitAspect {
    private static final DefaultRedisScript<Long> SCRIPT = new DefaultRedisScript<>();
    static {
        SCRIPT.setLocation(new ClassPathResource("scripts/rate_limit.lua"));
        SCRIPT.setResultType(Long.class);
    }
    private final StringRedisTemplate redis;
    private final RateLimitProperties properties;

    @Around("@annotation(com.scnu.interview_guide.common.annotation.RateLimit) || " +
            "@annotation(com.scnu.interview_guide.common.annotation.RateLimit.Container)")
    public Object around(ProceedingJoinPoint point) throws Throwable {
        if (!properties.isEnabled()) return point.proceed();
        var method = ((MethodSignature) point.getSignature()).getMethod();
        var rules = method.getAnnotationsByType(RateLimit.class);
        // 完整签名区分同名类、重载；同一方法各维度使用相同 Redis Cluster hash tag。
        String tag = DigestUtils.md5DigestAsHex(method.toGenericString().getBytes(StandardCharsets.UTF_8));
        List<String> keys = new ArrayList<>(rules.length);
        List<String> args = new ArrayList<>(1 + rules.length * 2);
        args.add(UUID.randomUUID().toString());
        for (int i = 0; i < rules.length; i++) {
            var rule = rules[i];
            long intervalMs = rule.timeUnit().toMillis(rule.interval());
            if (rule.count() <= 0 || intervalMs <= 0 || intervalMs > 86_400_000L) {
                throw new IllegalStateException("限流次数必须大于0，窗口须在1毫秒至1天之间");
            }
            String dimension = rule.dimension() == RateLimit.Dimension.GLOBAL ? "global" : "ip:" + clientIp();
            keys.add("ratelimit:{" + tag + "}:" + i + ":" + dimension);
            args.add(Integer.toString(rule.count()));
            args.add(Long.toString(intervalMs));
        }
        // Spring 自动先 EVALSHA，遇到 NOSCRIPT 回退 EVAL；Redis 故障交由统一异常处理返回500。
        Long result = redis.execute(SCRIPT, keys, args.toArray());
        if (result == null) throw new IllegalStateException("限流脚本未返回结果");
        if (result < 0) throw new RateLimitExceededException();
        if (result != 1) throw new IllegalStateException("限流脚本返回无效结果");
        return point.proceed();
    }

    /** 默认使用连接来源，仅信任明确配置的直接代理覆盖的 X-Real-IP。 */
    private String clientIp() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return "unknown";
        }
        HttpServletRequest request = attributes.getRequest();
        String remote = literal(request.getRemoteAddr());
        boolean trusted = properties.getTrustedProxies().stream().map(RateLimitAspect::literal)
                .anyMatch(ip -> !ip.isEmpty() && ip.equals(remote));
        if (trusted) {
            String forwarded = literal(request.getHeader("X-Real-IP"));
            if (!forwarded.isEmpty()) return forwarded;
        }
        return remote.isEmpty() ? "unknown" : remote;
    }

    private static String literal(String value) {
        if (value == null || value.isBlank()) return "";
        try { return InetAddress.ofLiteral(value.trim()).getHostAddress(); }
        catch (IllegalArgumentException error) { return ""; }
    }
}
