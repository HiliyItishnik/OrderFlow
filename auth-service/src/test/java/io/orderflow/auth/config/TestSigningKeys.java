package io.orderflow.auth.config;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

@Configuration(proxyBeanMethods = false)
@Profile("test")
class TestSigningKeys {
    @Bean
    SigningKeys testKeys() throws JOSEException {
        var generator = new RSAKeyGenerator(2048);
        return new SigningKeys(generator.generate(), generator.generate());
    }
}
