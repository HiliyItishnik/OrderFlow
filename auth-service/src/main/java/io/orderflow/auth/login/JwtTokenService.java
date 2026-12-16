package io.orderflow.auth.login;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.orderflow.auth.entity.Role;
import io.orderflow.auth.entity.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;

@Service
class JwtTokenService {
    private static final JwsHeader HEADER = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
    private final String issuer;
    private final JwtEncoder accessEncoder;
    private final JwtEncoder refreshEncoder;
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
        this.accessTtl = accessTtl;
        this.refreshTtl = refreshTtl;
    }

    TokenResponse issue(User user) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String subject = user.getId().toString();
        var roles = user.getRoles().stream().map(Role::getName).sorted().toList();
        var access = claims(subject, now, accessTtl, "access", "orderflow-api")
                .claim("roles", roles).build();
        var refresh = claims(subject, now, refreshTtl, "refresh", "auth-service").build();
        return new TokenResponse(sign(accessEncoder, access), sign(refreshEncoder, refresh),
                "Bearer", accessTtl.toSeconds(), refreshTtl.toSeconds());
    }

    private JwtClaimsSet.Builder claims(String subject, Instant now, Duration ttl, String use, String audience) {
        return JwtClaimsSet.builder()
                .issuer(issuer)
                .subject(subject)
                .audience(List.of(audience))
                .id(UUID.randomUUID().toString())
                .issuedAt(now)
                .expiresAt(now.plus(ttl))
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
