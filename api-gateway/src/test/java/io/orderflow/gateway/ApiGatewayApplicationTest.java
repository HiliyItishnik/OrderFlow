package io.orderflow.gateway;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JOSEException;
import io.orderflow.common.security.AccessPublicKey;
import io.orderflow.common.web.CorrelationId;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "management.health.redis.enabled=false",
            "gateway.cors.origins=http://localhost:3000",
            "gateway.rate-limit.public-per-minute=30",
            "gateway.rate-limit.user-per-minute=120"
        })
class ApiGatewayApplicationTest {
    @TempDir
    private static Path keys;

    @Autowired
    private WebTestClient client;

    @MockitoBean
    private RedisRequestQuota quota;

    @BeforeEach
    void allowRequests() {
        when(quota.retryAfterSeconds(anyString(), anyInt())).thenReturn(Mono.just(0L));
    }

    @Test
    void logsOnlyRequestMetadataOnSuccessAndDenial(CapturedOutput output) throws IOException {
        String path = "/api/v1/users/me";
        String token = TestTokens.access();
        client.get().uri(path + "?private=hidden-value")
                .header(CorrelationId.HEADER, "access-059-success")
                .headers(h -> h.setBearerAuth(token)).exchange().expectStatus().isOk()
                .expectBody().returnResult();
        client.get().uri(path).header(CorrelationId.HEADER, "access-059-denied")
                .exchange().expectStatus().isUnauthorized().expectBody().returnResult();
        assertAccessLog(output, "access-059-success", "current-user", 200, token);
        assertAccessLog(output, "access-059-denied", "unmatched", 401, token);
    }

    private static void assertAccessLog(CapturedOutput output, String id, String route, int status, String token)
            throws IOException {
        await().until(() -> output.getOut().lines().anyMatch(line ->
                line.contains(GatewayAccessLog.class.getName()) && line.contains(id)));
        var records = output.getOut().lines().filter(line -> line.contains(GatewayAccessLog.class.getName()))
                .filter(line -> line.contains(id)).toList();
        assertEquals(1, records.size());
        var event = new ObjectMapper().readTree(records.getFirst());
        assertEquals(id, event.path("correlationId").asText());
        assertEquals("GET", event.path("httpMethod").asText());
        assertEquals("/api/v1/users/me", event.path("httpPath").asText());
        assertEquals(status, event.path("httpStatus").asInt());
        assertEquals(route, event.path("routeId").asText());
        assertTrue(event.path("durationMs").asLong(-1) >= 0);
        assertFalse(records.getFirst().contains(token));
        assertFalse(records.getFirst().contains("hidden-value"));
    }

    @Test
    void publicQuotaUsesPeerIpAndIgnoresSpoofedForwardingHeaders() {
        when(quota.retryAfterSeconds(startsWith("ip:"), eq(30))).thenReturn(Mono.just(17L));
        client.post().uri("/api/v1/auth/login?probe=58")
                .header("X-Forwarded-For", "192.0.2.1").header("Forwarded", "for=192.0.2.1")
                .header("X-Real-IP", "192.0.2.1").header("X-User-Id", TestTokens.SUBJECT)
                .header(CorrelationId.HEADER, "quota-test").exchange().expectStatus().isEqualTo(429)
                .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "17")
                .expectHeader().valueEquals(CorrelationId.HEADER, "quota-test")
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().doesNotExist("X-Received-Uri")
                .expectBody().jsonPath("$.code").isEqualTo("TOO_MANY_REQUESTS")
                .jsonPath("$.instance").isEqualTo("/api/v1/auth/login");
        verify(quota).retryAfterSeconds("ip:127.0.0.1", 30);
    }

    @Test
    void protectedQuotaUsesVerifiedSubjectInsteadOfClientHeader() {
        String key = "user:" + TestTokens.SUBJECT;
        when(quota.retryAfterSeconds(key, 120)).thenReturn(Mono.just(3L));
        client.get().uri("/api/v1/users/me").headers(h -> h.setBearerAuth(TestTokens.access()))
                .header("X-User-Id", UUID.randomUUID().toString()).exchange().expectStatus().isEqualTo(429)
                .expectHeader().valueEquals(HttpHeaders.RETRY_AFTER, "3")
                .expectHeader().doesNotExist("X-Received-Uri");
        verify(quota).retryAfterSeconds(key, 120);
    }

    @Test
    void quotaFailureStopsProxyingAndDoesNotLeakDetails() {
        when(quota.retryAfterSeconds(anyString(), anyInt())).thenReturn(Mono.error(new IllegalStateException()));
        client.post().uri("/api/v1/auth/login").exchange().expectStatus().isEqualTo(503)
                .expectHeader().doesNotExist("X-Received-Uri")
                .expectBody().jsonPath("$.code").isEqualTo("SERVICE_UNAVAILABLE");
    }

    @Test
    void managementAndRejectedRequestsDoNotSpendQuota() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
        client.get().uri("/api/v1/users/me").exchange().expectStatus().isUnauthorized();
        verifyNoInteractions(quota);
    }

    @BeforeAll
    static void writeAccessPublicKey() throws IOException {
        Files.writeString(keys.resolve("access-public.pem"), TestTokens.publicKeyPem());
    }

    @Test
    void allowsCorsPreflightBeforeAuthentication() {
        client.options().uri("/api/v1/users/me")
                .header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization, Correlation-ID")
                .exchange().expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3000")
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "600")
                .expectHeader().exists(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS)
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)
                .expectHeader().doesNotExist("X-Received-Uri");
    }

    @ParameterizedTest
    @CsvSource({
        "https://untrusted.example, GET, Authorization",
        "http://localhost:3000, GET, X-User-Roles",
        "http://localhost:3000, TRACE, Authorization"
    })
    void rejectsUndeclaredCorsRequests(String origin, String method, String header) {
        client.options().uri("/api/v1/users/me")
                .header(HttpHeaders.ORIGIN, origin)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, method)
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, header)
                .exchange().expectStatus().isForbidden()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)
                .expectHeader().doesNotExist("X-Received-Uri");
    }

    @Test
    void allowedOriginStillRequiresAuthenticationAndCanReadErrorHeaders() {
        client.get().uri("/api/v1/users/me").header(HttpHeaders.ORIGIN, "http://localhost:3000")
                .exchange().expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:3000")
                .expectHeader().valueMatches(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, ".*Correlation-ID.*")
                .expectHeader().exists(CorrelationId.HEADER);
    }

    @ParameterizedTest
    @ValueSource(strings = {"*", "https://*.example.com", "https://example.com/path", "http://user@example.com"})
    void rejectsAmbiguousCorsConfiguration(String origin) {
        assertThrows(IllegalArgumentException.class, () -> new GatewayCorsConfig().apiCors(List.of(origin)));
    }

    @Test
    void rejectsShortRsaPublicKeys() {
        String pem = TestTokens.publicKeyPem(TestTokens.keyPair(1024).getPublic());
        var resource = new ByteArrayResource(pem.getBytes(StandardCharsets.US_ASCII));
        assertThrows(IllegalArgumentException.class, () -> AccessPublicKey.read(resource));
    }

    @Test
    void reportsHealthWithoutExternalServices() {
        client.get().uri("/actuator/health").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("UP");
    }

    @Test
    void doesNotExposeGatewayManagementRoutes() {
        client.get().uri("/actuator/gateway/routes")
                .headers(h -> h.setBearerAuth(TestTokens.withClaim("roles", List.of("ROLE_ADMIN")))).exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void requiresAdminForActuatorIndex() {
        client.get().uri("/actuator").headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isForbidden();
        String token = TestTokens.withClaim("roles", List.of("ROLE_USER", "ROLE_ADMIN"));
        client.get().uri("/actuator").headers(h -> h.setBearerAuth(token)).exchange()
                .expectStatus().isOk();
    }

    @ParameterizedTest
    @CsvSource({"GET, /api/v1/admin", "GET, /api/v1/admin/users/1", "POST, /api/v1/products",
                   "PUT, /api/v1/categories/1", "PATCH, /api/v1/products/1", "DELETE, /api/v1/categories/1"})
    void onlyAdminCanAccessRestrictedRoutes(String method, String path) {
        client.method(HttpMethod.valueOf(method)).uri(path + "?probe=45")
                .headers(h -> h.setBearerAuth(TestTokens.access()))
                .header("X-User-Roles", "ROLE_ADMIN")
                .header(CorrelationId.HEADER, "gateway-045").exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist("X-Received-Uri")
                .expectHeader().doesNotExist(HttpHeaders.WWW_AUTHENTICATE)
                .expectHeader().valueEquals(CorrelationId.HEADER, "gateway-045")
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.code").isEqualTo("FORBIDDEN")
                .jsonPath("$.status").isEqualTo(403)
                .jsonPath("$.instance").isEqualTo(path);

        String token = TestTokens.withClaim("roles", List.of("ROLE_ADMIN"));
        client.method(HttpMethod.valueOf(method)).uri(path).headers(h -> h.setBearerAuth(token)).exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Received-Uri", path)
                .expectHeader().valueEquals("X-Received-User-Roles", "ROLE_ADMIN");
    }

    @ParameterizedTest
    @CsvSource({"GET, /api/v1/products/1", "HEAD, /api/v1/categories", "POST, /api/v1/orders"})
    void bothRolesCanUseStandardRoutes(String method, String path) {
        for (String role : List.of("ROLE_USER", "ROLE_ADMIN")) {
            String token = TestTokens.withClaim("roles", List.of(role));
            client.method(HttpMethod.valueOf(method)).uri(path).headers(h -> h.setBearerAuth(token)).exchange()
                    .expectStatus().isOk()
                    .expectHeader().valueEquals("X-Received-Uri", path)
                    .expectHeader().valueEquals("X-Received-User-Roles", role);
        }
    }

    @Test
    void generatesCorrelationIdForUnmatchedRequests() {
        client.get().uri("/missing").headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isNotFound()
                .expectHeader().value(CorrelationId.HEADER, UUID::fromString);
    }

    @ParameterizedTest
    @ValueSource(strings = {"register", "login", "refresh", "logout"})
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
    void routesOnlyAuthenticatedProfileReads() {
        String path = "/api/v1/users/me";
        client.get().uri(path).exchange().expectStatus().isUnauthorized();
        client.get().uri(path).headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Received-Uri", path)
                .expectHeader().valueEquals("X-Authorization-Count", "1")
                .expectHeader().valueEquals("X-Received-User-Id", TestTokens.SUBJECT);
        client.post().uri(path).headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isNotFound();
        client.get().uri(path + "/").headers(h -> h.setBearerAuth(TestTokens.access())).exchange()
                .expectStatus().isNotFound();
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
    void forwardsVerifiedIdentityAndReplacesAllClientValues() {
        String token = TestTokens.withClaim("roles", List.of("ROLE_USER", "ROLE_SUPPORT", "ROLE_USER"));
        var result = client.get().uri("/test/identity")
                .headers(h -> h.setBearerAuth(token))
                .header("x-user-id", "forged", "other")
                .header("X-USER-ROLES", "ROLE_ADMIN", "ROLE_OWNER")
                .header(CorrelationId.HEADER, "gateway-044")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Received-Id", "gateway-044")
                .expectHeader().doesNotExist("X-User-Id")
                .expectHeader().doesNotExist("X-User-Roles")
                .expectBody().returnResult();
        assertEquals(List.of(TestTokens.SUBJECT), result.getResponseHeaders().get("X-Received-User-Id"));
        assertEquals(List.of("ROLE_USER,ROLE_SUPPORT"), result.getResponseHeaders().get("X-Received-User-Roles"));
    }

    @Test
    void doesNotAllowConnectionOptionsToRemoveVerifiedIdentity() {
        client.get().uri("/test/identity")
                .headers(h -> h.setBearerAuth(TestTokens.access()))
                .header(HttpHeaders.CONNECTION, "keep-alive, X-User-Id, x-user-roles, Authorization")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Authorization-Count", "1")
                .expectHeader().valueEquals("X-Received-User-Id", TestTokens.SUBJECT)
                .expectHeader().valueEquals("X-Received-User-Roles", "ROLE_USER");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "ROLE_SUPPORT", "ADMIN"})
    void rejectsTokensWithoutRecognizedRoles(String role) {
        var roles = role.isEmpty() ? List.of() : List.of(role);
        client.get().uri("/test/identity")
                .headers(h -> h.setBearerAuth(TestTokens.withClaim("roles", roles)))
                .header("X-User-Roles", "ROLE_ADMIN")
                .exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist("X-Received-Uri");
    }

    @ParameterizedTest
    @ValueSource(strings = {"register", "login", "refresh", "logout"})
    void stripsIdentityOnPublicRoutesEvenWithBearerToken(String operation) {
        client.post().uri("/api/v1/auth/" + operation)
                .headers(h -> h.setBearerAuth(TestTokens.access()))
                .header("x-user-id", "forged")
                .header("X-USER-ROLES", "ROLE_ADMIN")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}").exchange()
                .expectStatus().is2xxSuccessful()
                .expectHeader().valueEquals("X-Authorization-Count", "0")
                .expectHeader().doesNotExist("X-Received-User-Id")
                .expectHeader().doesNotExist("X-Received-User-Roles");
    }

    @Test
    void clientIdentityHeadersCannotReplaceAuthentication() {
        client.get().uri("/test/identity")
                .header("X-User-Id", TestTokens.SUBJECT)
                .header("X-User-Roles", "ROLE_ADMIN")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().doesNotExist("X-Received-Uri");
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

    static Stream<String> invalidTokens() throws JOSEException {
        var future = Date.from(Instant.now().plusSeconds(120));
        return Stream.of("malformed", TestTokens.wrongSignature(), TestTokens.expired(),
                TestTokens.wrongRsaAlgorithm(), TestTokens.legacyHmac(),
                TestTokens.withClaim("iss", "https://other.example.org"),
                TestTokens.withClaim("aud", "auth-service"),
                TestTokens.withClaim("token_use", "refresh"),
                TestTokens.withClaim("token_use", null),
                TestTokens.withClaim("sub", "invalid-id"),
                TestTokens.withClaim("jti", null),
                TestTokens.withClaim("roles", "ROLE_ADMIN"),
                TestTokens.withClaim("roles", List.of("ROLE_USER,ROLE_ADMIN")),
                TestTokens.withClaim("roles", List.of("ROLE_USER\r\nX-Other: value")),
                TestTokens.withClaim("exp", null),
                TestTokens.withClaim("iat", null),
                TestTokens.withClaim("iat", future),
                TestTokens.withClaim("nbf", future));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DownstreamStub {
        @Bean
        RouteLocator protectedTestRoute(RouteLocatorBuilder builder, DisposableServer downstream) {
            return builder.routes()
                    .route("protected-test", route -> route.path("/test/identity", "/api/v1/admin/**",
                            "/api/v1/products/**", "/api/v1/categories/**", "/api/v1/orders/**")
                            .uri("http://127.0.0.1:" + downstream.port()))
                    .build();
        }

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
                    .handle((request, response) -> {
                        var headers = request.requestHeaders();
                        int authCount = headers.getAll(HttpHeaders.AUTHORIZATION).size();
                        response.header("X-Authorization-Count", String.valueOf(authCount));
                        headers.getAll("X-User-Id").forEach(id -> response.addHeader("X-Received-User-Id", id));
                        headers.getAll("X-User-Roles").forEach(roles ->
                                response.addHeader("X-Received-User-Roles", roles));
                        return response.status(request.path().endsWith("/register") ? 201 : 200)
                                .header("X-Received-Uri", request.uri())
                                .header("X-Received-Id", headers.get(CorrelationId.HEADER))
                                .header("Content-Type", headers.get("Content-Type", MediaType.APPLICATION_JSON_VALUE))
                                .header(CorrelationId.HEADER, "downstream")
                                .send(request.receive().retain());
                    })
                    .bindNow();
        }

        @Bean
        DynamicPropertyRegistrar testProperties(DisposableServer downstream) {
            return registry -> {
                registry.add("AUTH_SERVICE_URL", () -> "http://127.0.0.1:" + downstream.port());
                registry.add("auth.jwt.access-public-key", () -> keys.resolve("access-public.pem").toUri().toString());
                registry.add("auth.jwt.issuer", () -> TestTokens.ISSUER);
            };
        }
    }
}
