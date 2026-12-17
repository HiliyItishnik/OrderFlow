package io.orderflow.gateway;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

final class TestTokens {
    static final String ISSUER = "https://auth.example.test";
    static final String SUBJECT = UUID.randomUUID().toString();
    private static final KeyPair KEYS = keyPair(2048);

    private TestTokens() {
    }

    static KeyPair keyPair(int bits) {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(bits);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
    }

    static String publicKeyPem(PublicKey key) {
        String encoded = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(key.getEncoded());
        return "-----BEGIN PUBLIC KEY-----\n" + encoded + "\n-----END PUBLIC KEY-----\n";
    }

    static String publicKeyPem() {
        return publicKeyPem(KEYS.getPublic());
    }

    static String access() {
        return sign(claims(), JWSAlgorithm.RS256, new RSASSASigner(KEYS.getPrivate()));
    }

    static String wrongSignature() {
        return sign(claims(), JWSAlgorithm.RS256, new RSASSASigner(keyPair(2048).getPrivate()));
    }

    static String wrongRsaAlgorithm() {
        return sign(claims(), JWSAlgorithm.RS512, new RSASSASigner(KEYS.getPrivate()));
    }

    static String legacyHmac() throws JOSEException {
        return sign(claims(), JWSAlgorithm.HS256, new MACSigner(new SecureRandom().generateSeed(32)));
    }

    static String expired() {
        return withClaim("exp", Date.from(Instant.now().minusSeconds(1)));
    }

    static String withClaim(String name, Object value) {
        return sign(claims().claim(name, value), JWSAlgorithm.RS256, new RSASSASigner(KEYS.getPrivate()));
    }

    private static JWTClaimsSet.Builder claims() {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer(ISSUER).audience("orderflow-api").subject(SUBJECT)
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(now.minusSeconds(60))).expirationTime(Date.from(now.plusSeconds(900)))
                .claim("token_use", "access").claim("roles", List.of("ROLE_USER"));
    }

    private static String sign(JWTClaimsSet.Builder claims, JWSAlgorithm algorithm, JWSSigner signer) {
        var token = new SignedJWT(new JWSHeader(algorithm), claims.build());
        try {
            token.sign(signer);
            return token.serialize();
        } catch (JOSEException ex) {
            throw new AssertionError(ex);
        }
    }
}
