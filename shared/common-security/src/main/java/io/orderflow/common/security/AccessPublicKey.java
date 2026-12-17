package io.orderflow.common.security;

import java.io.IOException;
import java.security.interfaces.RSAPublicKey;

import org.springframework.core.io.Resource;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.util.Assert;

public final class AccessPublicKey {
    private AccessPublicKey() {
    }

    public static RSAPublicKey read(Resource resource) throws IOException {
        try (var input = resource.getInputStream()) {
            RSAPublicKey key = RsaKeyConverters.x509().convert(input);
            Assert.notNull(key, "An X.509 RSA public key is required");
            Assert.isTrue(key.getModulus().bitLength() >= 2048, "Access token RSA key must be at least 2048 bits");
            return key;
        }
    }
}
