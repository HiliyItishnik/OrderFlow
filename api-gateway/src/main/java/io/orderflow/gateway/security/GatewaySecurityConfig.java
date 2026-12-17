package io.orderflow.gateway.security;

import java.time.Duration;
import java.util.HexFormat;
import javax.crypto.spec.SecretKeySpec;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.orderflow.common.web.ApiProblemType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.util.Assert;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Configuration(proxyBeanMethods = false)
public class GatewaySecurityConfig {
    private static final String USER = "ROLE_USER";
    private static final String ADMIN = "ROLE_ADMIN";
    private static final String[] CATALOG = {"/api/v1/products/**", "/api/v1/categories/**"};

    @Bean
    ReactiveJwtDecoder accessTokenDecoder(@Value("${auth.jwt.access-secret}") String secret,
            @Value("${auth.jwt.issuer}") String issuer) {
        Assert.isTrue(secret.matches("[0-9a-fA-F]{64}"), "Access signing key must be 32 bytes encoded as hex");
        var key = new SecretKeySpec(HexFormat.of().parseHex(secret), "HmacSHA256");
        var decoder = NimbusReactiveJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(Duration.ZERO), new AccessTokenValidator(issuer)));
        return decoder;
    }

    @Bean
    @Order(1)
    SecurityWebFilterChain publicRoutes(ServerHttpSecurity http) {
        // Login and refresh must work even if a client still sends an expired access token.
        return stateless(http)
                .securityMatcher(ServerWebExchangeMatchers.matchers(
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.GET, "/actuator/health"),
                        ServerWebExchangeMatchers.pathMatchers(HttpMethod.POST,
                                "/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/auth/refresh")))
                .authorizeExchange(routes -> routes.anyExchange().permitAll())
                .build();
    }

    @Bean
    @Order(2)
    SecurityWebFilterChain protectedRoutes(ServerHttpSecurity http, ObjectMapper mapper) {
        var roles = new JwtGrantedAuthoritiesConverter();
        roles.setAuthoritiesClaimName("roles");
        roles.setAuthorityPrefix("");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(roles);
        var authenticationConverter = new ReactiveJwtAuthenticationConverterAdapter(converter);
        ServerAuthenticationEntryPoint unauthorized = (exchange, ex) ->
                writeProblem(exchange, mapper, HttpStatus.UNAUTHORIZED, "Требуется действительный Access Token.");
        return stateless(http)
                .authorizeExchange(routes -> routes
                        .pathMatchers("/actuator/**", "/api/v1/admin/**").hasAuthority(ADMIN)
                        .pathMatchers(HttpMethod.GET, CATALOG).hasAnyAuthority(USER, ADMIN)
                        .pathMatchers(HttpMethod.HEAD, CATALOG).hasAnyAuthority(USER, ADMIN)
                        .pathMatchers(CATALOG).hasAuthority(ADMIN)
                        .anyExchange().hasAnyAuthority(USER, ADMIN))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler((exchange, ex) -> writeProblem(exchange, mapper,
                                HttpStatus.FORBIDDEN, "Недостаточно прав для доступа к ресурсу.")))
                .oauth2ResourceServer(resource -> resource.authenticationEntryPoint(unauthorized)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(authenticationConverter)))
                .build();
    }

    private static ServerHttpSecurity stateless(ServerHttpSecurity http) {
        return http.securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .requestCache(ServerHttpSecurity.RequestCacheSpec::disable);
    }

    private static Mono<Void> writeProblem(ServerWebExchange exchange, ObjectMapper mapper,
            HttpStatus status, String detail) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        if (status == HttpStatus.UNAUTHORIZED) {
            response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        }
        response.getHeaders().setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        var type = new ApiProblemType(status.name(), status, status.getReasonPhrase());
        var problem = type.create(detail, exchange.getRequest().getURI());
        return response.writeWith(Mono.fromCallable(() ->
                response.bufferFactory().wrap(mapper.writeValueAsBytes(problem))));
    }
}
