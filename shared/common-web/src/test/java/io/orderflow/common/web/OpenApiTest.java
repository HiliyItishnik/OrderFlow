package io.orderflow.common.web;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenApiTest {
    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void servesApiContractAndSwaggerUi() throws Exception {
        try (var context = new SpringApplicationBuilder(TestApplication.class)
                .run("--server.port=0", "--server.address=127.0.0.1", "--spring.application.name=order-service",
                        "--orderflow.openapi.version=v2", "--logging.level.root=WARN")) {
            String base = "http://127.0.0.1:" + context.getEnvironment().getRequiredProperty("local.server.port");
            JsonNode api = mapper.readTree(get(base + "/v3/api-docs"));
            assertEquals("order-service API", api.at("/info/title").asText());
            assertEquals("v2", api.at("/info/version").asText());
            assertEquals("bearer", api.at("/components/securitySchemes/bearerAuth/scheme").asText());
            assertTrue(api.at("/components/schemas/ApiProblem/properties/errors/items/properties").has("field"),
                    api::toPrettyString);
            assertFalse(api.has("security"));
            assertFalse(api.at("/paths/~1public/get").has("security"));
            var operation = api.at("/paths/~1orders/get");
            assertEquals("#/components/schemas/ApiProblem",
                    operation.at("/responses/400/content/application~1problem+json/schema/$ref").asText());
            assertTrue(operation.at("/security/0").has("bearerAuth"));
            assertEquals("Correlation-ID", operation.at("/parameters/0/name").asText());
            assertTrue(operation.at("/responses/200/headers").has("Correlation-ID"));
            assertTrue(get(base + "/swagger-ui.html").contains("swagger-ui-bundle.js"));
            assertFalse(get(base + "/swagger-ui/swagger-ui-bundle.js").isBlank());
            var config = mapper.readTree(get(base + "/v3/api-docs/swagger-config"));
            assertEquals("/v3/api-docs", config.path("url").asText());
        }
    }

    @Test
    void documentationCanBeDisabled() throws Exception {
        try (var context = new SpringApplicationBuilder(TestApplication.class)
                .run("--server.port=0", "--server.address=127.0.0.1", "--springdoc.api-docs.enabled=false",
                        "--springdoc.swagger-ui.enabled=false", "--logging.level.root=WARN")) {
            String base = "http://127.0.0.1:" + context.getEnvironment().getRequiredProperty("local.server.port");
            assertEquals("public", get(base + "/public"));
            assertEquals(404, request(base + "/v3/api-docs").statusCode());
            assertEquals(404, request(base + "/swagger-ui.html").statusCode());
        }
    }

    private HttpResponse<String> request(String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String get(String url) throws Exception {
        var response = request(url);
        assertEquals(200, response.statusCode(), url);
        return response.body();
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(TestController.class)
    static class TestApplication {
    }

    @RestController
    static class TestController {
        @GetMapping("/public")
        String catalog() {
            return "public";
        }

        @GetMapping("/orders")
        @SecurityRequirement(name = "bearerAuth")
        @ApiResponse(responseCode = "200", description = "Orders")
        @ApiResponse(responseCode = "400", description = "Invalid request",
                content = @Content(mediaType = "application/problem+json",
                        schema = @Schema(ref = "#/components/schemas/ApiProblem")))
        String orders() {
            return "orders";
        }
    }
}
