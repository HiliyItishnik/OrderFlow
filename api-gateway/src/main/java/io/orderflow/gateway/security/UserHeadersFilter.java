package io.orderflow.gateway.security;

import java.util.ArrayList;
import java.util.stream.Collectors;

import io.orderflow.common.security.UserHeaders;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.lang.Nullable;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
final class UserHeadersFilter implements GlobalFilter, Ordered {
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return exchange.getPrincipal()
                .ofType(JwtAuthenticationToken.class)
                .filter(JwtAuthenticationToken::isAuthenticated)
                .map(auth -> withUserHeaders(exchange, auth.getToken()))
                .switchIfEmpty(Mono.fromSupplier(() -> withUserHeaders(exchange, null)))
                .flatMap(chain::filter);
    }

    private static ServerWebExchange withUserHeaders(ServerWebExchange exchange, @Nullable Jwt jwt) {
        return exchange.mutate().request(request -> request.headers(headers -> {
            headers.remove(UserHeaders.USER_ID);
            headers.remove(UserHeaders.USER_ROLES);
            headers.remove(HttpHeaders.AUTHORIZATION);
            if (jwt != null) {
                protectFromConnectionOptions(headers);
                headers.setBearerAuth(jwt.getTokenValue());
                headers.set(UserHeaders.USER_ID, jwt.getSubject());
                String roles = jwt.getClaimAsStringList("roles").stream().distinct().collect(Collectors.joining(","));
                if (!roles.isEmpty()) {
                    headers.set(UserHeaders.USER_ROLES, roles);
                }
            }
        })).build();
    }

    private static void protectFromConnectionOptions(HttpHeaders headers) {
        // Gateway removes headers named in Connection just before proxying.
        var options = new ArrayList<>(headers.getConnection());
        if (options.removeIf(name -> HttpHeaders.AUTHORIZATION.equalsIgnoreCase(name)
                || UserHeaders.USER_ID.equalsIgnoreCase(name)
                || UserHeaders.USER_ROLES.equalsIgnoreCase(name))) {
            if (options.isEmpty()) {
                headers.remove(HttpHeaders.CONNECTION);
            } else {
                headers.setConnection(options);
            }
        }
    }
}
