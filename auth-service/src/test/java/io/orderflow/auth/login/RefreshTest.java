package io.orderflow.auth.login;

import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.orderflow.auth.repository.RoleRepository;
import io.orderflow.auth.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class RefreshTest {
    private static final String PATH = "/api/v1/auth/refresh";
    private final String email = UUID.randomUUID() + "@example.org";
    private final Map<String, String> credentials = Map.of("email", email, "password", "test-password");

    @Autowired
    private TestRestTemplate client;
    @Autowired
    private UserRepository users;
    @Value("${auth.jwt.access-secret}")
    private String accessSecret;
    @Value("${auth.jwt.refresh-secret}")
    private String refreshSecret;

    @AfterEach
    void cleanUp() {
        users.findByEmail(email).ifPresent(users::delete);
    }

    @Test
    void rotatesBothTokensAndReloadsRoles(@Autowired RoleRepository roles) throws Exception {
        JsonNode original = registerAndLogin();
        var user = users.findWithRolesByEmail(email).orElseThrow();
        user.assignRole(roles.findByName("ROLE_ADMIN").orElseThrow());
        users.saveAndFlush(user);

        JsonNode rotated = success(refresh(original.path("refreshToken").asText()));
        var previous = verified(original, "refreshToken", refreshSecret);
        var current = verified(rotated, "refreshToken", refreshSecret);
        var access = verified(rotated, "accessToken", accessSecret);
        assertEquals(user.getId().toString(), access.getSubject());
        assertEquals(List.of("ROLE_ADMIN", "ROLE_USER"), access.getStringListClaim("roles"));
        assertNotEquals(verified(original, "accessToken", accessSecret).getJWTID(), access.getJWTID());
        assertNotEquals(previous.getJWTID(), current.getJWTID());
        assertEquals(previous.getStringClaim("sid"), current.getStringClaim("sid"));
        assertEquals("refresh", current.getStringClaim("token_use"));
        assertEquals("Bearer", rotated.path("tokenType").asText());
        success(refresh(rotated.path("refreshToken").asText()));
    }

    @Test
    void replayRevokesOnlyTheAffectedLogin() {
        String old = registerAndLogin().path("refreshToken").asText();
        String independent = login().path("refreshToken").asText();
        String replacement = success(refresh(old)).path("refreshToken").asText();
        assertRejected(refresh(old));
        assertRejected(refresh(replacement));
        success(refresh(independent));
    }

    @Test
    void onlyOneConcurrentExchangeSucceeds() throws Exception {
        String token = registerAndLogin().path("refreshToken").asText();
        var start = new CyclicBarrier(2);
        Callable<ResponseEntity<JsonNode>> exchange = () -> {
            start.await(5, TimeUnit.SECONDS);
            return refresh(token);
        };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = pool.invokeAll(List.of(exchange, exchange), 30, TimeUnit.SECONDS);
            var a = requests.getFirst().get();
            var b = requests.getLast().get();
            boolean firstWon = a.getStatusCode() == HttpStatus.OK;
            JsonNode winner = success(firstWon ? a : b);
            assertRejected(firstWon ? b : a);
            assertRejected(refresh(winner.path("refreshToken").asText()));
        }
    }

    @Test
    void rejectsWrongSignaturePurposeIssuerAudienceAndExpiryWithoutConsumingToken() throws Exception {
        JsonNode pair = registerAndLogin();
        String token = pair.path("refreshToken").asText();
        var jwt = SignedJWT.parse(token);
        var claims = jwt.getJWTClaimsSet();
        assertRejected(refresh(pair.path("accessToken").asText()));
        assertRejected(refresh("invalid"));
        assertRejected(refresh(signed(jwt, claims, accessSecret)));
        for (var invalid : List.of(
                new JWTClaimsSet.Builder(claims).claim("token_use", "access"),
                new JWTClaimsSet.Builder(claims).issuer("https://other.example.org"),
                new JWTClaimsSet.Builder(claims).audience("orderflow-api"),
                new JWTClaimsSet.Builder(claims).expirationTime(Date.from(Instant.now().minusSeconds(1))),
                new JWTClaimsSet.Builder(claims).subject(UUID.randomUUID().toString()),
                new JWTClaimsSet.Builder(claims).claim("sid", null))) {
            assertRejected(refresh(signed(jwt, invalid.build(), refreshSecret)));
        }
        success(refresh(token));
    }

    @Test
    void disabledUserCannotRefreshEvenAfterReactivationOfAccount() {
        String token = registerAndLogin().path("refreshToken").asText();
        var user = users.findByEmail(email).orElseThrow();
        user.setEnabled(false);
        users.saveAndFlush(user);
        assertRejected(refresh(token));
        user.setEnabled(true);
        users.saveAndFlush(user);
        assertRejected(refresh(token));
    }

    @Test
    void expiredSessionIsRejectedAndDeletedUserLosesAllSessions(@Autowired JdbcTemplate jdbc) {
        String token = registerAndLogin().path("refreshToken").asText();
        var user = users.findByEmail(email).orElseThrow();
        assertEquals(1, jdbc.update("UPDATE auth.refresh_sessions SET expires_at = CURRENT_TIMESTAMP WHERE user_id = ?",
                user.getId()));
        assertRejected(refresh(token));
        String fresh = login().path("refreshToken").asText();
        users.delete(user);
        assertRejected(refresh(fresh));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM auth.refresh_sessions WHERE user_id = ?",
                Integer.class, user.getId()));
    }

    @Test
    void blankRefreshTokenGetsFieldError() {
        var response = refresh(" ");
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("refreshToken", response.getBody().at("/errors/0/field").asText());
    }

    private JsonNode registerAndLogin() {
        var response = client.postForEntity("/api/v1/auth/register", credentials, JsonNode.class);
        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        return login();
    }

    private JsonNode login() {
        return success(client.postForEntity("/api/v1/auth/login", credentials, JsonNode.class));
    }

    private ResponseEntity<JsonNode> refresh(String token) {
        return client.postForEntity(PATH, Map.of("refreshToken", token), JsonNode.class);
    }

    private static JsonNode success(ResponseEntity<JsonNode> response) {
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(response.getHeaders().getCacheControl().contains("no-store"));
        return response.getBody();
    }

    private static void assertRejected(ResponseEntity<JsonNode> response) {
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        JsonNode body = response.getBody();
        assertEquals("INVALID_REFRESH_TOKEN", body.path("code").asText());
        assertFalse(body.has("accessToken"));
        assertFalse(body.has("refreshToken"));
    }

    private static JWTClaimsSet verified(JsonNode pair, String field, String secret) throws Exception {
        var jwt = SignedJWT.parse(pair.path(field).asText());
        assertTrue(jwt.verify(new MACVerifier(HexFormat.of().parseHex(secret))));
        return jwt.getJWTClaimsSet();
    }

    private static String signed(SignedJWT source, JWTClaimsSet claims, String secret) throws Exception {
        var jwt = new SignedJWT(source.getHeader(), claims);
        jwt.sign(new MACSigner(HexFormat.of().parseHex(secret)));
        return jwt.serialize();
    }
}
