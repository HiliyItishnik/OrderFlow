package io.orderflow.auth;

import java.util.Set;

import io.orderflow.auth.entity.Role;
import io.orderflow.auth.entity.User;
import io.orderflow.auth.repository.RoleRepository;
import io.orderflow.auth.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Transactional
class AuthRepositoryTest {
    @Autowired
    private UserRepository users;

    @Autowired
    private RoleRepository roles;

    @Autowired
    private EntityManager em;

    @Test
    void verifiesSaltedBcryptHashAfterReload(@Autowired PasswordEncoder encoder) {
        assertInstanceOf(BCryptPasswordEncoder.class, encoder);
        String password = "test-password";
        String hash = encoder.encode(password);
        assertNotEquals(password, hash);
        assertNotEquals(hash, encoder.encode(password));

        User user = users.saveAndFlush(new User("buyer@example.org", hash));
        em.clear();

        String stored = users.findById(user.getId()).orElseThrow().getPasswordHash();
        assertEquals(hash, stored);
        assertTrue(encoder.matches(password, stored));
        assertFalse(encoder.matches("wrong-password", stored));
    }

    @Test
    void findsUserByStoredEmailWithoutLoadingRoles() {
        User user = users.saveAndFlush(new User(" Buyer@Example.org ", "test-hash"));
        em.clear();

        assertTrue(users.existsByEmail("buyer@example.org"));
        User found = users.findByEmail("buyer@example.org").orElseThrow();
        assertEquals(user.getId(), found.getId());
        assertFalse(em.getEntityManagerFactory().getPersistenceUnitUtil().isLoaded(found, "roles"));
    }

    @Test
    void findsRoleByStoredName() {
        Role role = roles.saveAndFlush(new Role(" reader "));
        em.clear();

        assertTrue(roles.existsByName("READER"));
        assertEquals(role.getId(), roles.findByName("READER").orElseThrow().getId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ROLE_USER", "ROLE_ADMIN"})
    void assignsSeededRoleWithoutCreatingOtherAssignments(String name) {
        Role role = roles.findByName(name).orElseThrow();
        User user = new User("buyer@example.org", "test-hash");
        user.assignRole(role);
        users.saveAndFlush(user);
        em.clear();

        User saved = users.findWithRolesByEmail(user.getEmail()).orElseThrow();
        assertEquals(Set.of(new Role(name)), saved.getRoles());
    }

    @Test
    void returnsEmptyResultsForMissingRecords() {
        assertFalse(users.existsByEmail("missing@example.org"));
        assertTrue(users.findByEmail("missing@example.org").isEmpty());
        assertTrue(users.findWithRolesByEmail("missing@example.org").isEmpty());
        assertFalse(roles.existsByName("MISSING"));
        assertTrue(roles.findByName("MISSING").isEmpty());
    }

    @Test
    void makesAllAssignedRolesAvailableAfterDetachingUser() {
        User user = new User("buyer@example.org", "test-hash");
        Role reader = roles.save(new Role("READER"));
        Role writer = roles.save(new Role("WRITER"));
        user.assignRole(reader);
        user.assignRole(writer);
        users.saveAndFlush(user);
        em.clear();

        User found = users.findWithRolesByEmail(user.getEmail()).orElseThrow();
        em.clear();
        assertEquals(Set.of(reader, writer), found.getRoles());
    }

    @Test
    void findsUserWithoutAssignedRoles() {
        User user = users.saveAndFlush(new User("buyer@example.org", "test-hash"));
        em.clear();

        User found = users.findWithRolesByEmail(user.getEmail()).orElseThrow();
        em.clear();
        assertTrue(found.getRoles().isEmpty());
    }
}
