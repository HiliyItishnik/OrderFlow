package io.orderflow.gateway;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
class RedisRequestQuota {
    // One atomic check across all gateways. Rejected requests never extend the window.
    private static final RedisScript<Long> CHECK = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
                redis.call('EXPIRE', KEYS[1], 60)
            end
            if count <= tonumber(ARGV[1]) then
                return 0
            end
            return math.max(1, math.ceil(redis.call('PTTL', KEYS[1]) / 1000))
            """, Long.class);

    private final ReactiveStringRedisTemplate redis;
    private final String namespace;

    RedisRequestQuota(ReactiveStringRedisTemplate redis,
            @Value("${gateway.rate-limit.namespace:orderflow:gateway:quota}") String namespace) {
        this.redis = redis;
        this.namespace = namespace;
    }

    Mono<Long> retryAfterSeconds(String client, int limit) {
        return redis.execute(CHECK, List.of(namespace + ":" + client), List.of(String.valueOf(limit)))
                .single();
    }
}
