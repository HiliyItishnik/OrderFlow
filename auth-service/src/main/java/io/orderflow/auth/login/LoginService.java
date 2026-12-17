package io.orderflow.auth.login;

import java.nio.charset.StandardCharsets;

import io.orderflow.common.web.ApiException;
import io.orderflow.common.web.ApiProblemType;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AccountStatusException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Service;

@Service
public class LoginService {
    private static final ApiProblemType INVALID_CREDENTIALS =
            new ApiProblemType("INVALID_CREDENTIALS", HttpStatus.UNAUTHORIZED, "Invalid credentials");

    private final AuthenticationManager authentication;
    private final RefreshSessionService sessions;

    public LoginService(AuthenticationManager authentication, RefreshSessionService sessions) {
        this.authentication = authentication;
        this.sessions = sessions;
    }

    public TokenResponse login(LoginRequest request) {
        String password = request.password();
        if (password.length() > 72 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw invalidCredentials();
        }

        var credentials = UsernamePasswordAuthenticationToken.unauthenticated(request.email(), password);
        try {
            var principal = (AccountDetailsService.Account) authentication.authenticate(credentials).getPrincipal();
            return sessions.open(principal.id());
        } catch (BadCredentialsException | AccountStatusException ex) {
            throw invalidCredentials();
        } finally {
            credentials.eraseCredentials();
        }
    }

    static ApiException invalidCredentials() {
        return new ApiException(INVALID_CREDENTIALS, "Неверный email или пароль.");
    }
}
