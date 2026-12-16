package io.orderflow.auth.login;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RefreshRequest(
        @NotBlank(message = "Укажите Refresh Token.")
        @Size(max = 4096, message = "Слишком длинный токен.")
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        @Schema(format = "password")
        String refreshToken) {

    @Override
    public String toString() {
        return "RefreshRequest[redacted]";
    }
}
