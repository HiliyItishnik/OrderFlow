package io.orderflow.auth.login;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import io.orderflow.auth.entity.User;
import io.orderflow.auth.repository.UserRepository;
import io.orderflow.common.web.ApiException;
import io.orderflow.common.web.ApiProblemType;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class LoginService {
    private static final ApiProblemType INVALID_CREDENTIALS =
            new ApiProblemType("INVALID_CREDENTIALS", HttpStatus.UNAUTHORIZED, "Invalid credentials");

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final RefreshSessionService sessions;
    private final String dummyHash;

    public LoginService(UserRepository users, PasswordEncoder encoder, RefreshSessionService sessions) {
        this.users = users;
        this.encoder = encoder;
        this.sessions = sessions;
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
    }

    public TokenResponse login(LoginRequest request) {
        String password = request.password();
        if (password.length() > 72 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw invalidCredentials();
        }

        var user = users.findWithRolesByEmail(request.email());
        // Perform the same BCrypt work even when the account does not exist.
        String hash = user.map(User::getPasswordHash).orElse(dummyHash);
        if (!encoder.matches(password, hash)) {
            throw invalidCredentials();
        }
        return sessions.open(user.filter(User::isEnabled).orElseThrow(LoginService::invalidCredentials));
    }

    private static ApiException invalidCredentials() {
        return new ApiException(INVALID_CREDENTIALS, "Неверный email или пароль.");
    }
}
