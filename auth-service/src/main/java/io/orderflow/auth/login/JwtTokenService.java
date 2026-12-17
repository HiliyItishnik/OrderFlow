package io.orderflow.auth.login;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import io.orderflow.auth.config.SigningKeys;
import io.orderflow.auth.entity.RefreshSession;
import io.orderflow.auth.entity.Role;
import io.orderflow.auth.entity.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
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
    private static final JwsHeader HEADER = JwsHeader.with(SignatureAlgorithm.RS256).type("JWT").build();
    private final String issuer;
    private final JwtEncoder accessEncoder;
    private final JwtEncoder refreshEncoder;
    private final JwtDecoder refreshDecoder;
    private final Duration accessTtl;
    private final Duration refreshTtl;

    JwtTokenService(@Value("${auth.jwt.issuer}") String issuer, SigningKeys keys,
            @Value("${auth.jwt.access-ttl}") Duration accessTtl,
            @Value("${auth.jwt.refresh-ttl}") Duration refreshTtl) throws JOSEException {
        Assert.hasText(issuer, "JWT issuer is required");
        Assert.isTrue(accessTtl.toSeconds() > 0 && accessTtl.toSeconds() < refreshTtl.toSeconds(),
                "JWT lifetimes must satisfy 0 < access TTL < refresh TTL in seconds");
        this.issuer = issuer;
        this.accessEncoder = encoder(keys.access());
        this.refreshEncoder = encoder(keys.refresh());
        var decoder = NimbusJwtDecoder.withPublicKey(keys.refresh().toRSAPublicKey())
                .signatureAlgorithm(SignatureAlgorithm.RS256).build();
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

    private static JwtEncoder encoder(RSAKey key) {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(key)));
    }

    private static String sign(JwtEncoder encoder, JwtClaimsSet claims) {
        return encoder.encode(JwtEncoderParameters.from(HEADER, claims)).getTokenValue();
    }
}
