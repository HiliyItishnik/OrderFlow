package io.orderflow.auth.registration;

import java.util.UUID;

public record RegistrationResponse(UUID id, String email) {
}
