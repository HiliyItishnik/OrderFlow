package io.orderflow.auth.config;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SigningKeysTest {
    @Test
    void derivesVerificationKeyFromPkcs8AndRejectsSharedKey() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var pair = generator.generateKeyPair();
        var pem = "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n";
        var key = SigningKeys.read(new ByteArrayResource(pem.getBytes(StandardCharsets.US_ASCII)));
        assertEquals((RSAPublicKey) pair.getPublic(), key.toRSAPublicKey());
        assertThrows(IllegalArgumentException.class, () -> new SigningKeys(key, key));
    }
}
