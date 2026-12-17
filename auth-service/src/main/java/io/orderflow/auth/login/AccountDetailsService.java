package io.orderflow.auth.login;

import java.util.UUID;

import io.orderflow.auth.entity.User;
import io.orderflow.auth.repository.UserRepository;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
final class AccountDetailsService implements UserDetailsService {
    private final UserRepository users;

    AccountDetailsService(UserRepository users) {
        this.users = users;
    }

    @Override
    public Account loadUserByUsername(String email) {
        return users.findWithRolesByEmail(User.normalizeEmail(email))
                .map(Account::new)
                .orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }

    static final class Account extends org.springframework.security.core.userdetails.User {
        private final UUID id;

        Account(User user) {
            super(user.getEmail(), user.getPasswordHash(), user.isEnabled(), true, true, true,
                    user.getRoles().stream().map(role -> new SimpleGrantedAuthority(role.getName())).toList());
            this.id = user.getId();
        }

        UUID id() {
            return id;
        }
    }
}
