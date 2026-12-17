package io.orderflow.gateway.security;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.Assert;

final class AccessTokenValidator implements OAuth2TokenValidator<Jwt> {
    private static final Pattern ROLE_NAME = Pattern.compile("[A-Z0-9._-]{1,64}");
    private final String issuer;

    AccessTokenValidator(String issuer) {
        Assert.hasText(issuer, "JWT issuer is required");
        this.issuer = issuer;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        Instant now = Instant.now();
        if (issuer.equals(token.getClaimAsString("iss"))
                && List.of("orderflow-api").equals(token.getAudience())
                && "access".equals(token.getClaimAsString("token_use"))
                && token.getIssuedAt() != null && !token.getIssuedAt().isAfter(now)
                && token.getExpiresAt() != null && token.getExpiresAt().isAfter(now)
                && isUuid(token.getSubject()) && isUuid(token.getId())
                && token.getClaims().get("roles") instanceof List<?> roles
                && roles.stream().allMatch(role -> role instanceof String name && ROLE_NAME.matcher(name).matches())) {
            return OAuth2TokenValidatorResult.success();
        }
        return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
    }

    private static boolean isUuid(String value) {
        try {
            return value != null && UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }
}
