package io.orderflow.auth;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.RequestEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AuthServiceApplicationTest {
    @Autowired
    private TestRestTemplate client;

    @Test
    void appliesAuthSchemaMigration(@Autowired JdbcTemplate jdbc) {
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM information_schema.schemata WHERE LOWER(schema_name) = 'auth'", Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM databasechangelog WHERE id = '001-create-auth-schema' AND author = 'orderflow'",
                Integer.class));
    }

    @Test
    void reportsHealthAndPreservesCorrelationId() {
        var request = RequestEntity.get("/actuator/health").header("Correlation-ID", "auth-31").build();
        var response = client.exchange(request, JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("UP", response.getBody().path("status").asText());
        assertEquals("auth-31", response.getHeaders().getFirst("Correlation-ID"));
    }

    @Test
    void publishesServiceOpenApiDocument() {
        var response = client.getForEntity("/v3/api-docs", JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("auth-service API", response.getBody().at("/info/title").asText());
        var registration = response.getBody().at("/paths/~1api~1v1~1auth~1register/post/responses");
        assertEquals("Пользователь создан", registration.path("201").path("description").asText());
        var login = response.getBody().at("/paths/~1api~1v1~1auth~1login/post/responses");
        assertEquals("Токены выданы", login.path("200").path("description").asText());
        var refresh = response.getBody().at("/paths/~1api~1v1~1auth~1refresh/post/responses");
        assertEquals("Токены обновлены", refresh.path("200").path("description").asText());
        var logout = response.getBody().at("/paths/~1api~1v1~1auth~1logout/post/responses");
        assertEquals("Сессия закрыта или отсутствует", logout.path("204").path("description").asText());
    }

    @Test
    void servesSwaggerUiWithoutAuthentication() {
        var response = client.getForEntity("/swagger-ui/index.html", String.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
    }

    @Test
    void requiresAuthenticationOutsidePublicRoutes() {
        var request = RequestEntity.get("/api/private?example=value").header("Correlation-ID", "auth-37").build();
        var response = client.exchange(request, JsonNode.class);
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        assertEquals("UNAUTHORIZED", response.getBody().path("code").asText());
        assertEquals("/api/private", response.getBody().path("instance").asText());
        assertEquals("auth-37", response.getHeaders().getFirst("Correlation-ID"));
    }

    @Test
    void rejectsPostWithoutCsrfToken() {
        var response = client.postForEntity("/api/private", null, JsonNode.class);
        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals("FORBIDDEN", response.getBody().path("code").asText());
    }

    @Test
    void usesSharedProblemFormatForMissingPublicResources() {
        var response = client.getForEntity("/swagger-ui/missing.js", JsonNode.class);
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        assertEquals("NOT_FOUND", response.getBody().path("code").asText());
    }
}
