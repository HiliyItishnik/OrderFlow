package io.orderflow.auth.login;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.orderflow.auth.entity.User;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LoginRequest(
        @NotBlank(message = "Укажите email.")
        @Email(message = "Некорректный формат email.")
        @Size(max = 254, message = "Email должен содержать не более 254 символов.")
        String email,
        @NotBlank(message = "Укажите пароль.")
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        @Schema(format = "password")
        String password) {

    public LoginRequest {
        if (email != null) {
            email = User.normalizeEmail(email);
        }
    }

    @Override
    public String toString() {
        return "LoginRequest[redacted]";
    }
}
