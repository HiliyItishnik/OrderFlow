package io.orderflow.common.web;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Positive;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HttpContractTest {
    private final HttpClient client = HttpClient.newHttpClient();
    private final ObjectMapper mapper = new ObjectMapper();
    private ConfigurableApplicationContext context;
    private String base;

    @BeforeAll
    void start() {
        context = new SpringApplicationBuilder(TestApplication.class)
                .run("--server.port=0", "--server.address=127.0.0.1", "--logging.level.root=WARN");
        base = "http://127.0.0.1:" + context.getEnvironment().getRequiredProperty("local.server.port");
    }

    @AfterAll
    void stop() {
        client.close();
        if (context != null) {
            context.close();
        }
    }

    @Test
    void keepsParallelRequestsSeparateAcrossRealHttpCalls() throws Exception {
        var pending = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        for (int i = 0; i < 12; i++) {
            String id = "request-" + i;
            var request = request("/forward").header(CorrelationId.HEADER, id).build();
            pending.add(client.sendAsync(request, HttpResponse.BodyHandlers.ofString()));
        }
        for (int i = 0; i < pending.size(); i++) {
            String id = "request-" + i;
            var response = pending.get(i).get(20, TimeUnit.SECONDS);
            assertEquals(200, response.statusCode());
            assertEquals(List.of(id), response.headers().allValues(CorrelationId.HEADER));
            assertEquals(List.of(id, id, id), mapper.readValue(response.body(), List.class));
        }
    }

    @Test
    void returnsGeneratedIdOnValidationFailureWithoutEchoingQuery() throws Exception {
        var request = request("/search?limit=0&token=secret").build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(400, response.statusCode());
        String id = response.headers().firstValue(CorrelationId.HEADER).orElseThrow();
        assertEquals(UUID.fromString(id).toString(), id);
        var body = mapper.readTree(response.body());
        assertEquals("VALIDATION_FAILED", body.path("code").asText());
        assertEquals("/search", body.path("instance").asText());
        assertEquals("limit", body.at("/errors/0/field").asText());
        assertFalse(response.body().contains("secret"));
    }

    @Test
    void preservesMaximumLengthIdOnBusinessError() throws Exception {
        String id = "a".repeat(128);
        var request = request("/conflict").header(CorrelationId.HEADER, id).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(409, response.statusCode());
        assertEquals(List.of(id), response.headers().allValues(CorrelationId.HEADER));
        assertEquals("application/problem+json", response.headers().firstValue("Content-Type").orElseThrow());
        assertEquals("ORDER_CONFLICT", mapper.readTree(response.body()).path("code").asText());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({ProbeController.class, GlobalExceptionHandler.class})
    static class TestApplication {
    }

    @RestController
    static class ProbeController {
        private final RestClient client;

        ProbeController(RestClient.Builder builder) {
            client = builder.build();
        }

        @GetMapping("/forward")
        List<String> forward(HttpServletRequest request) {
            String before = MDC.get(CorrelationId.KEY);
            String received = client.get().uri("http://127.0.0.1:" + request.getLocalPort() + "/receive")
                    .retrieve().body(String.class);
            return List.of(before, received, MDC.get(CorrelationId.KEY));
        }

        @GetMapping("/receive")
        String receive(@RequestHeader(CorrelationId.HEADER) String id) {
            return id;
        }

        @GetMapping("/search")
        int search(@RequestParam("limit") @Positive int limit) {
            return limit;
        }

        @GetMapping("/conflict")
        void conflict() {
            var type = new ApiProblemType("ORDER_CONFLICT", HttpStatus.CONFLICT, "Order conflict");
            throw new ApiException(type, "Order already exists.");
        }
    }
}
