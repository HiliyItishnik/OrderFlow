package io.orderflow.auth.login;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.RSAKey;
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
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class LoginTest {
    private static final String PATH = "/api/v1/auth/login";
    private static final String PASSWORD = " тестовый-пароль ";
    private final String email = UUID.randomUUID() + "@example.org";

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
    void issuesSeparatelySignedTokensWithDistinctClaimsAfterRegistration() throws JOSEException {
        String id = register(PASSWORD);
        var response = login(" " + email.toUpperCase(Locale.ROOT) + " ", PASSWORD);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(response.getHeaders().getCacheControl().contains("no-store"));
        JsonNode body = response.getBody();
        assertEquals("Bearer", body.path("tokenType").asText());
        assertEquals(900, body.path("expiresIn").asLong());
        assertEquals(604800, body.path("refreshExpiresIn").asLong());

        String access = body.path("accessToken").asText();
        String refresh = body.path("refreshToken").asText();
        JwtDecoder accessDecoder = decoder(keys.access());
        JwtDecoder refreshDecoder = decoder(keys.refresh());
        Jwt apiToken = accessDecoder.decode(access);
        Jwt refreshToken = refreshDecoder.decode(refresh);
        assertClaims(apiToken, id, "access", "orderflow-api", Duration.ofMinutes(15));
        assertClaims(refreshToken, id, "refresh", "auth-service", Duration.ofDays(7));
        assertEquals(List.of("ROLE_USER"), apiToken.getClaimAsStringList("roles"));
        assertFalse(refreshToken.hasClaim("roles"));
        assertNotEquals(apiToken.getId(), refreshToken.getId());
        assertThrows(JwtException.class, () -> accessDecoder.decode(refresh));
        assertThrows(JwtException.class, () -> refreshDecoder.decode(access));
    }

    @Test
    void authenticatesByNormalizedEmailAndErasesCredentials(@Autowired AuthenticationManager authentication) {
        String id = register(PASSWORD);
        var request = UsernamePasswordAuthenticationToken.unauthenticated(" " + email.toUpperCase(Locale.ROOT),
                PASSWORD);
        var result = authentication.authenticate(request);
        var account = (AccountDetailsService.Account) result.getPrincipal();
        assertEquals(id, account.id().toString());
        assertEquals(email, result.getName());
        var roles = result.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
        assertEquals(List.of("ROLE_USER"), roles);
        assertNull(result.getCredentials());
        assertNull(account.getPassword());
    }

    @Test
    void returnsSameFailureForUnknownEmailWrongPasswordAndDisabledAccount() {
        JsonNode unknown = assertUnauthorized(login(email, PASSWORD));
        register(PASSWORD);
        assertEquals(unknown, assertUnauthorized(login(email, PASSWORD.strip())));
        var user = users.findByEmail(email).orElseThrow();
        user.setEnabled(false);
        users.saveAndFlush(user);
        assertEquals(unknown, assertUnauthorized(login(email, PASSWORD)));
    }

    @Test
    void nextLoginUsesCurrentRolesAndFreshTokenIds(@Autowired RoleRepository roles) throws JOSEException {
        register(PASSWORD);
        var first = login(email, PASSWORD).getBody();
        var user = users.findWithRolesByEmail(email).orElseThrow();
        user.assignRole(roles.findByName("ROLE_ADMIN").orElseThrow());
        users.saveAndFlush(user);

        var second = login(email, PASSWORD).getBody();
        var access = decoder(keys.access());
        var refresh = decoder(keys.refresh());
        Jwt current = access.decode(second.path("accessToken").asText());
        assertEquals(List.of("ROLE_ADMIN", "ROLE_USER"), current.getClaimAsStringList("roles"));
        assertNotEquals(access.decode(first.path("accessToken").asText()).getId(), current.getId());
        assertNotEquals(refresh.decode(first.path("refreshToken").asText()).getId(),
                refresh.decode(second.path("refreshToken").asText()).getId());
    }

    @Test
    void profileUsesVerifiedSubjectAndCurrentRoles(@Autowired RoleRepository roles) {
        String id = register(PASSWORD);
        String access = login(email, PASSWORD).getBody().path("accessToken").asText();
        var user = users.findWithRolesByEmail(email).orElseThrow();
        user.assignRole(roles.findByName("ROLE_ADMIN").orElseThrow());
        user = users.saveAndFlush(user);

        var request = RequestEntity.get("/api/v1/users/me")
                .header("Authorization", "Bearer " + access)
                .header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Roles", "ROLE_OTHER").build();
        var response = client.exchange(request, JsonNode.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(response.getHeaders().getCacheControl().contains("no-store"));
        var profile = response.getBody();
        assertEquals(3, profile.size());
        assertEquals(id, profile.path("id").asText());
        assertEquals(email, profile.path("email").asText());
        assertEquals("ROLE_ADMIN", profile.at("/roles/0").asText());
        assertEquals("ROLE_USER", profile.at("/roles/1").asText());

        user.setEnabled(false);
        users.saveAndFlush(user);
        assertEquals(HttpStatus.FORBIDDEN, client.exchange(request, JsonNode.class).getStatusCode());
        users.delete(user);
        assertEquals(HttpStatus.FORBIDDEN, client.exchange(request, JsonNode.class).getStatusCode());
    }

    @Test
    void profileRejectsClientIdentityAndRefreshTokens() {
        register(PASSWORD);
        var request = RequestEntity.get("/api/v1/users/me")
                .header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Roles", "ROLE_ADMIN").build();
        assertEquals(HttpStatus.UNAUTHORIZED, client.exchange(request, JsonNode.class).getStatusCode());
        var token = login(email, PASSWORD).getBody().path("refreshToken").asText();
        var invalid = RequestEntity.get("/api/v1/users/me").header("Authorization", "Bearer " + token).build();
        var response = client.exchange(invalid, JsonNode.class);
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals("Bearer", response.getHeaders().getFirst("WWW-Authenticate"));
        assertEquals("UNAUTHORIZED", response.getBody().path("code").asText());
    }

    @Test
    void rejectsPasswordBeyondBcryptByteLimitEvenIfPrefixMatches() {
        String password = "я".repeat(36);
        register(password);
        assertEquals(HttpStatus.OK, login(email, password).getStatusCode());
        assertUnauthorized(login(email, password + "x"));
    }

    @Test
    void reportsInvalidInputWithoutTokens() {
        var response = login("malformed", " ");
        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        JsonNode body = response.getBody();
        assertEquals("VALIDATION_FAILED", body.path("code").asText());
        assertEquals("email", body.at("/errors/0/field").asText());
        assertEquals("password", body.at("/errors/1/field").asText());
        assertFalse(body.has("accessToken"));
        assertFalse(body.has("refreshToken"));
    }

    @Test
    void rejectsUnsafeSigningConfiguration() {
        var accessTtl = Duration.ofMinutes(15);
        var refreshTtl = Duration.ofDays(7);
        assertThrows(IllegalArgumentException.class, () -> new SigningKeys(keys.access(), keys.access()));
        assertThrows(IllegalArgumentException.class,
                () -> new SigningKeys(keys.access().toPublicJWK(), keys.refresh()));
        assertThrows(IllegalArgumentException.class, () -> new JwtTokenService("issuer", keys, refreshTtl, accessTtl));
    }

    private String register(String password) {
        var response = client.postForEntity("/api/v1/auth/register",
                Map.of("email", email, "password", password), JsonNode.class);
        assertEquals(HttpStatus.CREATED, response.getStatusCode());
        return response.getBody().path("id").asText();
    }

    private ResponseEntity<JsonNode> login(String address, String password) {
        return client.postForEntity(PATH, Map.of("email", address, "password", password), JsonNode.class);
    }

    private static JsonNode assertUnauthorized(ResponseEntity<JsonNode> response) {
        assertEquals(HttpStatus.UNAUTHORIZED, response.getStatusCode());
        assertEquals(MediaType.APPLICATION_PROBLEM_JSON, response.getHeaders().getContentType());
        JsonNode body = response.getBody();
        assertEquals("INVALID_CREDENTIALS", body.path("code").asText());
        assertFalse(body.has("accessToken"));
        assertFalse(body.has("refreshToken"));
        return body;
    }

    private static JwtDecoder decoder(RSAKey key) throws JOSEException {
        return NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build();
    }

    private static void assertClaims(Jwt token, String id, String use, String audience, Duration ttl) {
        assertEquals("RS256", token.getHeaders().get("alg"));
        assertEquals("https://auth.example.test", token.getIssuer().toString());
        assertEquals(id, token.getSubject());
        assertEquals(List.of(audience), token.getAudience());
        assertEquals(use, token.getClaimAsString("token_use"));
        assertEquals(ttl, Duration.between(token.getIssuedAt(), token.getExpiresAt()));
        assertFalse(token.hasClaim("email"));
        assertFalse(token.hasClaim("passwordHash"));
    }
}
