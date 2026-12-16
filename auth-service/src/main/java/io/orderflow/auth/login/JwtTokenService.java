package io.orderflow.auth.login;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.orderflow.auth.entity.RefreshSession;
import io.orderflow.auth.entity.Role;
import io.orderflow.auth.entity.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

@Service
class JwtTokenService {
    private static final JwsHeader HEADER = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
    private final String issuer;
    private final JwtEncoder accessEncoder;
    private final JwtEncoder refreshEncoder;
    private final JwtDecoder refreshDecoder;
    private final Duration accessTtl;
    private final Duration refreshTtl;

    JwtTokenService(@Value("${auth.jwt.issuer}") String issuer,
            @Value("${auth.jwt.access-secret}") String accessSecret,
            @Value("${auth.jwt.refresh-secret}") String refreshSecret,
            @Value("${auth.jwt.access-ttl}") Duration accessTtl,
            @Value("${auth.jwt.refresh-ttl}") Duration refreshTtl) {
        Assert.hasText(issuer, "JWT issuer is required");
        Assert.isTrue(!accessSecret.equalsIgnoreCase(refreshSecret), "JWT signing keys must differ");
        Assert.isTrue(accessTtl.toSeconds() > 0 && accessTtl.toSeconds() < refreshTtl.toSeconds(),
                "JWT lifetimes must satisfy 0 < access TTL < refresh TTL in seconds");
        this.issuer = issuer;
        this.accessEncoder = encoder(accessSecret);
        this.refreshEncoder = encoder(refreshSecret);
        var key = new SecretKeySpec(HexFormat.of().parseHex(refreshSecret), "HmacSHA256");
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new JwtTimestampValidator(Duration.ZERO));
        this.refreshDecoder = decoder;
        this.accessTtl = accessTtl;
        this.refreshTtl = refreshTtl;
    }

    record RefreshClaims(UUID userId, UUID sessionId, UUID tokenId) {
    }

    Optional<RefreshClaims> verifyRefresh(String raw) {
        try {
            var jwt = refreshDecoder.decode(raw);
            Instant now = Instant.now();
            if (!issuer.equals(jwt.getClaimAsString("iss")) || !"refresh".equals(jwt.getClaimAsString("token_use"))
                    || !List.of("auth-service").equals(jwt.getAudience())
                    || jwt.getExpiresAt() == null || !jwt.getExpiresAt().isAfter(now)
                    || jwt.getIssuedAt() == null || jwt.getIssuedAt().isAfter(now)) {
                return Optional.empty();
            }
            return Optional.of(new RefreshClaims(uuid(jwt.getSubject()), uuid(jwt.getClaimAsString("sid")),
                    uuid(jwt.getId())));
        } catch (JwtException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static UUID uuid(String value) {
        Assert.hasText(value, "Missing token identifier");
        return UUID.fromString(value);
    }

    Instant refreshExpiry(Instant now) {
        return now.truncatedTo(ChronoUnit.SECONDS).plusSeconds(refreshTtl.toSeconds());
    }

    TokenResponse issue(User user, RefreshSession session, Instant now) {
        Instant issuedAt = now.truncatedTo(ChronoUnit.SECONDS);
        String subject = user.getId().toString();
        var roles = user.getRoles().stream().map(Role::getName).sorted().toList();
        var access = claims(subject, issuedAt, "access", "orderflow-api")
                .id(UUID.randomUUID().toString()).expiresAt(issuedAt.plusSeconds(accessTtl.toSeconds()))
                .claim("roles", roles).build();
        var refresh = claims(subject, issuedAt, "refresh", "auth-service")
                .id(session.getTokenId().toString()).expiresAt(session.getExpiresAt())
                .claim("sid", session.getId().toString()).build();
        return new TokenResponse(sign(accessEncoder, access), sign(refreshEncoder, refresh),
                "Bearer", accessTtl.toSeconds(), refreshTtl.toSeconds());
    }

    private JwtClaimsSet.Builder claims(String subject, Instant now, String use, String audience) {
        return JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(subject)
                .audience(List.of(audience))
                .issuedAt(now)
                .claim("token_use", use);
    }

    private static JwtEncoder encoder(String secret) {
        Assert.isTrue(secret.matches("[0-9a-fA-F]{64}"), "Each JWT signing key must be 32 bytes encoded as hex");
        return new NimbusJwtEncoder(new ImmutableSecret<>(HexFormat.of().parseHex(secret)));
    }

    private static String sign(JwtEncoder encoder, JwtClaimsSet claims) {
        return encoder.encode(JwtEncoderParameters.from(HEADER, claims)).getTokenValue();
    }
}
