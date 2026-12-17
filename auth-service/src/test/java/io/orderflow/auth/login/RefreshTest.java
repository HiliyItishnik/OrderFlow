package io.orderflow.auth.login;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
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
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.orderflow.auth.config.SigningKeys;
import io.orderflow.auth.repository.RoleRepository;
import io.orderflow.auth.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.RequestEntity;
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
    @Autowired
    private SigningKeys keys;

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
        var previous = verified(original, "refreshToken", keys.refresh());
        var current = verified(rotated, "refreshToken", keys.refresh());
        var access = verified(rotated, "accessToken", keys.access());
        assertEquals(user.getId().toString(), access.getSubject());
        assertEquals(List.of("ROLE_ADMIN", "ROLE_USER"), access.getStringListClaim("roles"));
        assertNotEquals(verified(original, "accessToken", keys.access()).getJWTID(), access.getJWTID());
        assertNotEquals(previous.getJWTID(), current.getJWTID());
        assertEquals(previous.getStringClaim("sid"), current.getStringClaim("sid"));
        assertEquals("refresh", current.getStringClaim("token_use"));
        assertEquals("Bearer", rotated.path("tokenType").asText());
        success(refresh(rotated.path("refreshToken").asText()));
    }

    @Test
    void storesOnlyTheCurrentRefreshDigestAndRejectsMismatches(@Autowired JdbcTemplate jdbc) throws Exception {
        String original = registerAndLogin().path("refreshToken").asText();
        UUID userId = users.findByEmail(email).orElseThrow().getId();
        String query = "SELECT token_hash FROM auth.refresh_sessions WHERE user_id = ?";
        assertEquals(sha256(original), jdbc.queryForObject(query, String.class, userId));

        String rotated = success(refresh(original)).path("refreshToken").asText();
        assertNotEquals(original, rotated);
        assertEquals(sha256(rotated), jdbc.queryForObject(query, String.class, userId));

        jdbc.update("UPDATE auth.refresh_sessions SET token_hash = ? WHERE user_id = ?", sha256(original), userId);
        assertRejected(refresh(rotated));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM auth.refresh_sessions WHERE user_id = ?",
                Integer.class, userId));
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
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
    void logoutIsIdempotentAndRevokesOnlyTheSignedSession() {
        String old = registerAndLogin().path("refreshToken").asText();
        String rotated = success(refresh(old)).path("refreshToken").asText();
        String independent = login().path("refreshToken").asText();
        assertLoggedOut(old);
        assertRejected(refresh(rotated));
        assertLoggedOut(old);
        success(refresh(independent));
    }

    @Test
    void logoutRequiresAValidRefreshSignatureToRevokeAnything() throws Exception {
        var pair = registerAndLogin();
        var token = SignedJWT.parse(pair.path("refreshToken").asText());
        assertLoggedOut(signed(token, token.getJWTClaimsSet(), keys.access()));
        assertLoggedOut(pair.path("accessToken").asText());
        assertLoggedOut("invalid");
        var current = success(refresh(token.serialize())).path("refreshToken").asText();
        assertLoggedOut(current);
        assertRejected(refresh(current));
    }

    @Test
    void missingLogoutTokenGetsFieldError() {
        var response = client.postForEntity("/api/v1/auth/logout", Map.of(), JsonNode.class);
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("refreshToken", response.getBody().at("/errors/0/field").asText());
    }

    private void assertLoggedOut(String raw) {
        var response = client.postForEntity("/api/v1/auth/logout", Map.of("refreshToken", raw), String.class);
        assertEquals(HttpStatus.NO_CONTENT, response.getStatusCode());
        assertTrue(response.getHeaders().getCacheControl().contains("no-store"));
        assertFalse(response.hasBody());
    }

    @Test
    void expiryRolesAndLogoutFollowTheAccessTokenLifetime() throws Exception {
        JsonNode pair = registerAndLogin();
        var access = SignedJWT.parse(pair.path("accessToken").asText());
        var claims = access.getJWTClaimsSet();
        var expired = new JWTClaimsSet.Builder(claims)
                .issueTime(Date.from(Instant.now().minusSeconds(901)))
                .expirationTime(Date.from(Instant.now().minusSeconds(1))).build();
        var forbidden = new JWTClaimsSet.Builder(claims).claim("roles", List.of("ROLE_GUEST")).build();
        assertEquals(HttpStatus.UNAUTHORIZED, profile(signed(access, expired, keys.access())).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, profile(signed(access, forbidden, keys.access())).getStatusCode());
        assertEquals(HttpStatus.OK, profile(access.serialize()).getStatusCode());
        String refreshToken = pair.path("refreshToken").asText();
        assertLoggedOut(refreshToken);
        assertRejected(refresh(refreshToken));
        assertEquals(HttpStatus.OK, profile(access.serialize()).getStatusCode());
    }

    @Test
    void logoutAndRefreshRaceCannotLeaveAUsableRefreshToken() throws Exception {
        String original = registerAndLogin().path("refreshToken").asText();
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var rotation = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return refresh(original);
            });
            var logout = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                assertLoggedOut(original);
                return null;
            });
            logout.get(15, TimeUnit.SECONDS);
            var result = rotation.get(15, TimeUnit.SECONDS);
            if (result.getStatusCode() == HttpStatus.OK) {
                assertRejected(refresh(success(result).path("refreshToken").asText()));
            } else {
                assertRejected(result);
            }
            assertRejected(refresh(original));
        }
    }

    private ResponseEntity<JsonNode> profile(String accessToken) {
        var request = RequestEntity.get("/api/v1/users/me").header("Authorization", "Bearer " + accessToken).build();
        return client.exchange(request, JsonNode.class);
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
        assertRejected(refresh(signed(jwt, claims, keys.access())));
        for (var invalid : List.of(
                new JWTClaimsSet.Builder(claims).claim("token_use", "access"),
                new JWTClaimsSet.Builder(claims).issuer("https://other.example.org"),
                new JWTClaimsSet.Builder(claims).audience("orderflow-api"),
                new JWTClaimsSet.Builder(claims).expirationTime(Date.from(Instant.now().minusSeconds(1))),
                new JWTClaimsSet.Builder(claims).subject(UUID.randomUUID().toString()),
                new JWTClaimsSet.Builder(claims).claim("sid", null))) {
            assertRejected(refresh(signed(jwt, invalid.build(), keys.refresh())));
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

    private static JWTClaimsSet verified(JsonNode pair, String field, RSAKey key) throws Exception {
        var jwt = SignedJWT.parse(pair.path(field).asText());
        assertTrue(jwt.verify(new RSASSAVerifier(key.toRSAPublicKey())));
        return jwt.getJWTClaimsSet();
    }

    private static String signed(SignedJWT source, JWTClaimsSet claims, RSAKey key) throws Exception {
        var jwt = new SignedJWT(source.getHeader(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }
}
