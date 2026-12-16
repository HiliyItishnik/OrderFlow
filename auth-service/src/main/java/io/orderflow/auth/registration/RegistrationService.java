package io.orderflow.auth.registration;

import io.orderflow.auth.entity.User;
import io.orderflow.auth.repository.RoleRepository;
import io.orderflow.auth.repository.UserRepository;
import io.orderflow.common.web.ApiException;
import io.orderflow.common.web.ApiProblemType;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RegistrationService {
    private static final ApiProblemType EMAIL_ALREADY_EXISTS =
            new ApiProblemType("EMAIL_ALREADY_EXISTS", HttpStatus.CONFLICT, "Email already registered");

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder encoder;
    private final TransactionTemplate transactions;

    public RegistrationService(UserRepository users, RoleRepository roles, PasswordEncoder encoder,
            TransactionTemplate transactions) {
        this.users = users;
        this.roles = roles;
        this.encoder = encoder;
        this.transactions = transactions;
    }

    public RegistrationResponse register(RegistrationRequest request) {
        String email = request.email();
        if (users.existsByEmail(email)) {
            throw duplicateEmail();
        }

        String hash = encoder.encode(request.password());
        try {
            return transactions.execute(status -> {
                var role = roles.findByName("ROLE_USER")
                        .orElseThrow(() -> new IllegalStateException("Missing ROLE_USER"));
                User user = new User(email, hash);
                user.assignRole(role);
                users.save(user);
                return new RegistrationResponse(user.getId(), user.getEmail());
            });
        } catch (DataIntegrityViolationException ex) {
            // A concurrent registration may have committed after the initial lookup.
            if (users.existsByEmail(email)) {
                throw duplicateEmail();
            }
            throw ex;
        }
    }

    private static ApiException duplicateEmail() {
        return new ApiException(EMAIL_ALREADY_EXISTS, "Пользователь с таким email уже зарегистрирован.");
    }
}
