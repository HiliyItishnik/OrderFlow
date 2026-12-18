package io.orderflow.gateway;

import java.time.Duration;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
final class RequestQuotaFilter implements GlobalFilter, Ordered {
    private static final Logger LOG = LoggerFactory.getLogger(RequestQuotaFilter.class);
    private final RedisRequestQuota quota;
    private final GatewayProblems problems;
    private final int publicLimit;
    private final int userLimit;

    RequestQuotaFilter(RedisRequestQuota quota, GatewayProblems problems,
            @Value("${gateway.rate-limit.public-per-minute}") int publicLimit,
            @Value("${gateway.rate-limit.user-per-minute}") int userLimit) {
        Assert.isTrue(publicLimit > 0 && userLimit > 0, "Request limits must be positive");
        this.quota = quota;
        this.problems = problems;
        this.publicLimit = publicLimit;
        this.userLimit = userLimit;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return exchange.getPrincipal().ofType(JwtAuthenticationToken.class)
                .filter(JwtAuthenticationToken::isAuthenticated)
                .map(auth -> UUID.fromString(auth.getToken().getSubject()))
                .flatMap(id -> quota.retryAfterSeconds("user:" + id, userLimit))
                .switchIfEmpty(Mono.defer(() -> quota.retryAfterSeconds("ip:" + peerAddress(exchange), publicLimit)))
                .timeout(Duration.ofSeconds(2))
                .doOnError(error -> LOG.warn("Rate limit check failed ({})", error.getClass().getSimpleName()))
                .onErrorReturn(-1L)
                .flatMap(delay -> {
                    if (delay < 0) {
                        return problems.write(exchange, HttpStatus.SERVICE_UNAVAILABLE,
                                "Не удалось проверить лимит запросов.");
                    }
                    if (delay > 0) {
                        exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, delay.toString());
                        return problems.write(exchange, HttpStatus.TOO_MANY_REQUESTS,
                                "Превышен лимит запросов. Повторите попытку позже.");
                    }
                    return chain.filter(exchange);
                });
    }

    private static String peerAddress(ServerWebExchange exchange) {
        var peer = exchange.getRequest().getRemoteAddress();
        return peer == null || peer.getAddress() == null ? "unknown" : peer.getAddress().getHostAddress();
    }
}
