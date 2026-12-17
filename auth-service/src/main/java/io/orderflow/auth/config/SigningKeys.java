package io.orderflow.auth.config;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;

import com.nimbusds.jose.jwk.RSAKey;
import org.springframework.core.io.Resource;
import org.springframework.security.converter.RsaKeyConverters;
import org.springframework.util.Assert;

public record SigningKeys(RSAKey access, RSAKey refresh) {
    public SigningKeys {
        Assert.isTrue(access.isPrivate() && refresh.isPrivate(), "Private RSA keys are required");
        Assert.isTrue(access.size() >= 2048 && refresh.size() >= 2048, "RSA keys must be at least 2048 bits");
        Assert.isTrue(!access.getModulus().equals(refresh.getModulus()), "JWT signing keys must differ");
    }

    static RSAKey read(Resource resource) throws IOException, GeneralSecurityException {
        try (var input = resource.getInputStream()) {
            var key = RsaKeyConverters.pkcs8().convert(input);
            Assert.isInstanceOf(RSAPrivateCrtKey.class, key, "Expected an RSA private key in PKCS#8 format");
            var privateKey = (RSAPrivateCrtKey) key;
            var spec = new RSAPublicKeySpec(privateKey.getModulus(), privateKey.getPublicExponent());
            var publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
            return new RSAKey.Builder(publicKey).privateKey(privateKey).build();
        }
    }

    @Override
    public String toString() {
        return "SigningKeys[redacted]";
    }
}
