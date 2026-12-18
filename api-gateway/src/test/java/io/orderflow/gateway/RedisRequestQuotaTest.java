package io.orderflow.gateway;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.data.redis.DataRedisTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import reactor.core.publisher.Flux;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataRedisTest(properties = {
    "spring.data.redis.host=127.0.0.1",
    "spring.data.redis.port=${REDIS_TEST_PORT}",
    "spring.data.redis.password=${REDIS_TEST_PASSWORD:}"
})
@Import(RedisRequestQuota.class)
@EnabledIfEnvironmentVariable(named = "REDIS_TEST_PORT", matches = "[0-9]+")
class RedisRequestQuotaTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private RedisRequestQuota quota;

    @Autowired
    private ReactiveStringRedisTemplate redis;

    @Test
    void enforcesOneWindowAcrossConcurrentClientsWithoutExtendingIt() {
        String client = "user:" + UUID.randomUUID();
        String key = "orderflow:gateway:quota:" + client;
        var results = Flux.range(0, 100).flatMap(i -> quota.retryAfterSeconds(client, 5), 100)
                .collectList().block(TIMEOUT);
        assertEquals(100, results.size());
        assertEquals(5, results.stream().filter(delay -> delay == 0).count());
        assertEquals(95, results.stream().filter(delay -> delay > 0 && delay <= 60).count());
        assertEquals(0L, quota.retryAfterSeconds("user:" + UUID.randomUUID(), 5).block(TIMEOUT));

        assertTrue(redis.expire(key, Duration.ofSeconds(5)).block(TIMEOUT));
        long retryAfter = quota.retryAfterSeconds(client, 5).block(TIMEOUT);
        assertTrue(retryAfter > 0 && retryAfter <= 5);
        assertTrue(redis.expire(key, Duration.ofMillis(100)).block(TIMEOUT));
        await().atMost(TIMEOUT).until(() -> Boolean.FALSE.equals(redis.hasKey(key).block(TIMEOUT)));
        assertEquals(0L, quota.retryAfterSeconds(client, 5).block(TIMEOUT));
        assertTrue(redis.getExpire(key).block(TIMEOUT).isPositive());
    }
}
