package io.orderflow.common.web;

import org.springframework.core.Ordered;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

public final class CorrelationIdWebFilter implements WebFilter, Ordered {
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String id = CorrelationId.resolve(exchange.getRequest().getHeaders().get(CorrelationId.HEADER));
        var forwarded = exchange.mutate()
                .request(builder -> builder.headers(headers -> headers.set(CorrelationId.HEADER, id)))
                .build();
        // A proxied response may already contain the downstream service's header.
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set(CorrelationId.HEADER, id);
            return Mono.empty();
        });
        return chain.filter(forwarded).contextWrite(context -> context.put(CorrelationId.KEY, id));
    }
}
