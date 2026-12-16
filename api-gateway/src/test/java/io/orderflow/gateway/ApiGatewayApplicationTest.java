package io.orderflow.gateway;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import io.orderflow.common.web.CorrelationId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiGatewayApplicationTest {
    @Autowired
    private WebTestClient client;

    @Test
    void reportsHealthWithoutExternalServices() {
        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void doesNotExposeGatewayManagementRoutes() {
        client.get().uri("/actuator/gateway/routes").headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void generatesCorrelationIdForUnmatchedRequests() {
        client.get().uri("/missing").headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isNotFound()
                .expectHeader().value(CorrelationId.HEADER, UUID::fromString);
    }

    @ParameterizedTest
    @ValueSource(strings = {"register", "login", "refresh"})
    void forwardsAuthPostsWithoutRewritingRequest(String operation) {
        String uri = "/api/v1/auth/" + operation + "?probe=42";
        String body = "{\"probe\":42}";
        var result = client.post().uri(uri)
                .header(CorrelationId.HEADER, "gateway-042")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().isEqualTo(operation.equals("register") ? 201 : 200)
                .expectHeader().valueEquals("X-Received-Uri", uri)
                .expectHeader().valueEquals("X-Received-Id", "gateway-042")
                .expectHeader().contentType(MediaType.APPLICATION_JSON)
                .expectBody(String.class).isEqualTo(body)
                .returnResult();
        assertEquals(List.of("gateway-042"), result.getResponseHeaders().get(CorrelationId.HEADER));
    }

    @Test
    void doesNotForwardGetToAuthService() {
        client.get().uri("/api/v1/auth/login").headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isNotFound();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/auth/internal", "/api/v1/auth/login/", "/api/v1/auth/login/extra"})
    void doesNotForwardOtherAuthPaths(String path) {
        client.post().uri(path).headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void authenticatesSubjectAndRolesFromSignedAccessToken() {
        client.get().uri("/test/principal").headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.id").isEqualTo(TestTokens.SUBJECT)
                .jsonPath("$.roles[0]").isEqualTo("ROLE_USER");
    }

    @Test
    void expiredAccessTokenDoesNotBlockPublicRefresh() {
        client.post().uri("/api/v1/auth/refresh")
                .headers(h -> h.setBearerAuth(TestTokens.expired()))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}").exchange()
                .expectStatus().isOk();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/test/principal", "/api/v1/auth/login", "/api/v1/auth/internal", "/actuator/env"})
    void rejectsAnonymousRequestsOutsidePublicRoutes(String path) {
        client.get().uri(path + "?probe=43")
                .header(CorrelationId.HEADER, "gateway-043").exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .expectHeader().valueEquals(CorrelationId.HEADER, "gateway-043")
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHORIZED")
                .jsonPath("$.instance").isEqualTo(path);
    }

    @ParameterizedTest(name = "Rejected token {index}")
    @MethodSource("invalidTokens")
    void rejectsInvalidBearerToken(String token) {
        client.get().uri("/test/principal").headers(h -> h.setBearerAuth(token)).exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHORIZED");
    }

    static Stream<String> invalidTokens() {
        var future = Date.from(Instant.now().plusSeconds(120));
        return Stream.of("malformed", TestTokens.wrongSignature(), TestTokens.expired(),
                TestTokens.withClaim("iss", "https://other.example.org"),
                TestTokens.withClaim("aud", "auth-service"),
                TestTokens.withClaim("token_use", "refresh"),
                TestTokens.withClaim("token_use", null),
                TestTokens.withClaim("sub", "invalid-id"),
                TestTokens.withClaim("jti", null),
                TestTokens.withClaim("roles", "ROLE_ADMIN"),
                TestTokens.withClaim("exp", null),
                TestTokens.withClaim("iat", null),
                TestTokens.withClaim("iat", future),
                TestTokens.withClaim("nbf", future));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AuthServiceStub {
        @Bean
        RouterFunction<ServerResponse> protectedEndpoint() {
            return RouterFunctions.route().GET("/test/principal", request ->
                    request.principal().cast(Authentication.class).flatMap(auth ->
                            ServerResponse.ok().bodyValue(Map.of("id", auth.getName(), "roles",
                                    auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList()))))
                    .build();
        }

        @Bean(destroyMethod = "disposeNow")
        DisposableServer downstream() {
            return HttpServer.create().host("127.0.0.1").port(0)
                    .handle((request, response) -> response
                            .status(request.path().endsWith("/register") ? 201 : 200)
                            .header("X-Received-Uri", request.uri())
                            .header("X-Received-Id", request.requestHeaders().get(CorrelationId.HEADER))
                            .header("Content-Type", request.requestHeaders().get("Content-Type"))
                            .header(CorrelationId.HEADER, "downstream")
                            .send(request.receive().retain()))
                    .bindNow();
        }

        @Bean
        DynamicPropertyRegistrar testProperties(DisposableServer downstream) {
            return registry -> {
                registry.add("AUTH_SERVICE_URL", () -> "http://127.0.0.1:" + downstream.port());
                registry.add("auth.jwt.access-secret", TestTokens::secret);
                registry.add("auth.jwt.issuer", () -> TestTokens.ISSUER);
            };
        }
    }
}
