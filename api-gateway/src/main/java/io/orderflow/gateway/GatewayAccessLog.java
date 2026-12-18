package io.orderflow.gateway;

import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

@Component
final class GatewayAccessLog implements WebFilter, Ordered {
    private static final Logger LOG = LoggerFactory.getLogger(GatewayAccessLog.class);

    @Override
    public int getOrder() {
        // After CorrelationIdWebFilter and before CORS and authentication.
        return Ordered.HIGHEST_PRECEDENCE + 15;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        long start = System.nanoTime();
        return chain.filter(exchange)
                .doOnSuccess(ignored -> record(exchange, start, "completed", HttpStatus.OK.value()))
                .doOnError(error -> record(exchange, start, "error", error instanceof ErrorResponse response
                        ? response.getStatusCode().value() : HttpStatus.INTERNAL_SERVER_ERROR.value()))
                .doOnCancel(() -> record(exchange, start, "cancelled", 0));
    }

    private static void record(ServerWebExchange exchange, long start, String outcome, int fallbackStatus) {
        var request = exchange.getRequest();
        var status = exchange.getResponse().getStatusCode();
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        LOG.atInfo()
                .addKeyValue("httpMethod", request.getMethod().name())
                .addKeyValue("httpPath", request.getURI().getRawPath())
                .addKeyValue("routeId", route == null ? "unmatched" : route.getId())
                .addKeyValue("httpStatus", status == null ? fallbackStatus : status.value())
                .addKeyValue("outcome", outcome)
                .addKeyValue("durationMs", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
                .log("Gateway request");
    }
}
