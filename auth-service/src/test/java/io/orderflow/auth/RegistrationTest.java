package io.orderflow.auth;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import io.orderflow.auth.entity.Role;
import io.orderflow.auth.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RegistrationTest {
    private static final String PATH = "/api/v1/auth/register";
    private final String email = UUID.randomUUID() + "@example.org";

    @Autowired
    private TestRestTemplate client;
    @Autowired
    private UserRepository users;
    @Autowired
    private PasswordEncoder encoder;

    @AfterEach
    void removeTestUser() {
        users.findByEmail(email).ifPresent(users::delete);
    }

    @Test
    void createsOnlyRegularUserWithNormalizedEmailAndHashedPassword() {
        String password = "я".repeat(36);
        var response = client.postForEntity(PATH, Map.of(
                "email", " " + email.toUpperCase(Locale.ROOT) + " ", "password", password,
                "roles", List.of("ROLE_ADMIN"), "enabled", false), JsonNode.class);

        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        var saved = users.findWithRolesByEmail(email).orElseThrow();
        assertTrue(saved.isEnabled());
        assertEquals(Set.of(new Role("ROLE_USER")), saved.getRoles());
        assertNotEquals(password, saved.getPasswordHash());
        assertTrue(encoder.matches(password, saved.getPasswordHash()));
        JsonNode body = response.getBody();
        assertEquals(2, body.size());
        assertEquals(saved.getId().toString(), body.path("id").asText());
        assertEquals(email, body.path("email").asText());
    }

    @Test
    void rejectsDuplicateNormalizedEmailWithoutReplacingUser() {
        var first = register(email, "password-one");
        assertEquals(HttpStatus.CREATED, first.getStatusCode());
        var second = register(" " + email.toUpperCase(Locale.ROOT) + " ", "password-two");
        assertConflict(second);
        var saved = users.findByEmail(email).orElseThrow();
        assertEquals(first.getBody().path("id").asText(), saved.getId().toString());
        assertTrue(encoder.matches("password-one", saved.getPasswordHash()));
    }

    @Test
    void onlyOneConcurrentRegistrationSucceeds() throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> {
                start.await();
                return register(email, "password-one");
            });
            var second = executor.submit(() -> {
                start.await();
                return register(email, "password-two");
            });
            start.countDown();
            var a = first.get(30, TimeUnit.SECONDS);
            var b = second.get(30, TimeUnit.SECONDS);
            boolean firstWon = a.getStatusCode() == HttpStatus.CREATED;
            assertEquals(HttpStatus.CREATED, (firstWon ? a : b).getStatusCode());
            assertConflict(firstWon ? b : a);
        }
        assertEquals(Set.of(new Role("ROLE_USER")), users.findWithRolesByEmail(email).orElseThrow().getRoles());
    }

    @Test
    void reportsBothInvalidFieldsWithoutEchoingThePassword() {
        var response = register("invalid", "secret");
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        JsonNode body = response.getBody();
        assertEquals("VALIDATION_FAILED", body.path("code").asText());
        assertEquals("email", body.at("/errors/0/field").asText());
        assertEquals("password", body.at("/errors/1/field").asText());
        assertFalse(body.toString().contains("secret"));
    }

    @Test
    void rejectsMissingFields() {
        var response = client.postForEntity(PATH, Map.of(), JsonNode.class);
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals(2, response.getBody().path("errors").size());
    }

    @Test
    void rejectsBlankAndOversizedPasswordsBeforeSaving() {
        for (String password : List.of("        ", "я".repeat(36) + "a")) {
            var response = register(email, password);
            assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
            assertEquals("password", response.getBody().at("/errors/0/field").asText());
        }
        assertFalse(users.existsByEmail(email));
    }

    private ResponseEntity<JsonNode> register(String address, String password) {
        return client.postForEntity(PATH, Map.of("email", address, "password", password), JsonNode.class);
    }

    private static void assertConflict(ResponseEntity<JsonNode> response) {
        assertEquals(HttpStatus.CONFLICT, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        assertEquals("EMAIL_ALREADY_EXISTS", response.getBody().path("code").asText());
    }
}
