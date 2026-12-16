package io.orderflow.gateway;

import java.util.List;
import java.util.UUID;

import io.orderflow.common.web.CorrelationId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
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

    @Test
    void forwardsCorrelationIdAndReturnsOneHeaderEvenWhenDownstreamAddsItsOwn() {
        var result = client.get().uri("/test/echo")
                .header(CorrelationId.HEADER, "gateway-041")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("gateway-041")
                .returnResult();
        assertEquals(List.of("gateway-041"), result.getResponseHeaders().get(CorrelationId.HEADER));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestRoutes {
        @Bean(destroyMethod = "disposeNow")
        DisposableServer downstream() {
            return HttpServer.create().host("127.0.0.1").port(0)
                    .handle((request, response) -> response.header(CorrelationId.HEADER, "downstream")
                            .sendString(Mono.justOrEmpty(request.requestHeaders().get(CorrelationId.HEADER))))
                    .bindNow();
        }

        @Bean
        RouteLocator testRoute(RouteLocatorBuilder builder, DisposableServer downstream) {
            return builder.routes()
                    .route("test-echo", route -> route.path("/test/echo")
                            .uri("http://127.0.0.1:" + downstream.port()))
                    .build();
        }
    }
}
