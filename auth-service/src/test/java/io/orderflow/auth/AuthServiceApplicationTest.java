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
    }

    @Test
    void usesSharedProblemFormatForUnknownRoutes() {
        var response = client.getForEntity("/missing", JsonNode.class);
        assertEquals(HttpStatus.NOT_FOUND, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        assertEquals("NOT_FOUND", response.getBody().path("code").asText());
    }
}
