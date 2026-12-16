package io.orderflow.gateway;

import java.util.List;
import java.util.UUID;

import io.orderflow.common.web.CorrelationId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.test.web.reactive.server.WebTestClient;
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
        client.get().uri("/actuator/gateway/routes").exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void generatesCorrelationIdForUnmatchedRequests() {
        client.get().uri("/missing").exchange()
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
        client.get().uri("/api/v1/auth/login").exchange()
                .expectStatus().isNotFound();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/auth/internal", "/api/v1/auth/login/", "/api/v1/auth/login/extra"})
    void doesNotForwardOtherAuthPaths(String path) {
        client.post().uri(path).exchange()
                .expectStatus().isNotFound();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AuthServiceStub {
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
        DynamicPropertyRegistrar authServiceUrl(DisposableServer downstream) {
            return registry -> registry.add("AUTH_SERVICE_URL", () -> "http://127.0.0.1:" + downstream.port());
        }
    }
}
