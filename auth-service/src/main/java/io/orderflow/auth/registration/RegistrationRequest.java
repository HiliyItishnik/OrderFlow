package io.orderflow.auth.registration;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.orderflow.auth.entity.User;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegistrationRequest(
        @NotBlank(message = "Укажите email.")
        @Email(message = "Некорректный формат email.")
        @Size(max = 254, message = "Email должен содержать не более 254 символов.")
        String email,
        @RegistrationPassword
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        @Schema(format = "password", minLength = 8, requiredMode = Schema.RequiredMode.REQUIRED,
                description = "Максимум 72 байта в UTF-8")
        String password) {

    public RegistrationRequest {
        if (email != null) {
            email = User.normalizeEmail(email);
        }
    }

    @Override
    public String toString() {
        return "RegistrationRequest[redacted]";
    }
}
