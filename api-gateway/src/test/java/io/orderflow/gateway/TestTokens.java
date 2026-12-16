package io.orderflow.gateway;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

final class TestTokens {
    static final String ISSUER = "https://auth.example.test";
    static final String SUBJECT = UUID.randomUUID().toString();
    private static final byte[] KEY = new SecureRandom().generateSeed(32);

    private TestTokens() {
    }

    static String secret() {
        return HexFormat.of().formatHex(KEY);
    }

    static String access() {
        return sign(claims(), KEY);
    }

    static String wrongSignature() {
        return sign(claims(), new SecureRandom().generateSeed(32));
    }

    static String expired() {
        return withClaim("exp", Date.from(Instant.now().minusSeconds(1)));
    }

    static String withClaim(String name, Object value) {
        return sign(claims().claim(name, value), KEY);
    }

    private static JWTClaimsSet.Builder claims() {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER).audience("orderflow-api").subject(SUBJECT)
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(now.minusSeconds(60))).expirationTime(Date.from(now.plusSeconds(900)))
                .claim("token_use", "access").claim("roles", List.of("ROLE_USER"));
    }

    private static String sign(JWTClaimsSet.Builder claims, byte[] key) {
        var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
        try {
            token.sign(new MACSigner(key));
            return token.serialize();
        } catch (JOSEException ex) {
            throw new AssertionError(ex);
        }
    }
}
