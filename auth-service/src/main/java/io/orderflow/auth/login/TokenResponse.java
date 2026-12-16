package io.orderflow.auth.login;

import io.swagger.v3.oas.annotations.media.Schema;

public record TokenResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        @Schema(description = "Срок действия Access Token в секундах") long expiresIn,
        @Schema(description = "Срок действия Refresh Token в секундах") long refreshExpiresIn) {

    @Override
    public String toString() {
        return "TokenResponse[redacted]";
    }
}
