package io.orderflow.auth;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Transactional
class UserRoleMigrationTest {
    private static final String INSERT_USER =
            "INSERT INTO auth.users (id, email, password_hash) VALUES (?, ?, 'test-hash')";
    private static final String ASSIGN_ROLE = "INSERT INTO auth.user_roles (user_id, role_id) VALUES (?, ?)";
    private final UUID userId = UUID.randomUUID();

    @Autowired
    private JdbcTemplate jdbc;

    private long roleId;

    @BeforeEach
    void createUserAndRole() {
        jdbc.update(INSERT_USER, userId, "test@example.org");
        jdbc.update("INSERT INTO auth.roles (name) VALUES ('TEST_READER')");
        roleId = jdbc.queryForObject("SELECT id FROM auth.roles WHERE name = 'TEST_READER'", Long.class);
    }

    @Test
    void rejectsDuplicateEmail() {
        assertThrows(DuplicateKeyException.class,
                () -> jdbc.update(INSERT_USER, UUID.randomUUID(), "test@example.org"));
    }

    @Test
    void requiresNormalizedEmail() {
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update(INSERT_USER, UUID.randomUUID(), "Other@example.org"));
    }

    @Test
    void rejectsDuplicateRoleName() {
        assertThrows(DuplicateKeyException.class,
                () -> jdbc.update("INSERT INTO auth.roles (name) VALUES ('TEST_READER')"));
    }

    @Test
    void rejectsDuplicateAssignment() {
        jdbc.update(ASSIGN_ROLE, userId, roleId);
        assertThrows(DuplicateKeyException.class, () -> jdbc.update(ASSIGN_ROLE, userId, roleId));
    }

    @Test
    void rejectsMissingUser() {
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(ASSIGN_ROLE, UUID.randomUUID(), roleId));
    }

    @Test
    void rejectsMissingRole() {
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(ASSIGN_ROLE, userId, -1L));
    }

    @Test
    void protectsAssignedRoleFromDeletion() {
        jdbc.update(ASSIGN_ROLE, userId, roleId);
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("DELETE FROM auth.roles WHERE id = ?", roleId));
    }

    @Test
    void deletingUserRemovesOnlyTheirAssignments() {
        UUID otherId = UUID.randomUUID();
        jdbc.update(INSERT_USER, otherId, "other@example.org");
        jdbc.update(ASSIGN_ROLE, userId, roleId);
        jdbc.update(ASSIGN_ROLE, otherId, roleId);
        jdbc.update("INSERT INTO auth.roles (name) VALUES ('TEST_WRITER')");
        jdbc.update("INSERT INTO auth.user_roles SELECT ?, id FROM auth.roles WHERE name = 'TEST_WRITER'", userId);

        jdbc.update("DELETE FROM auth.users WHERE id = ?", userId);

        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM auth.user_roles WHERE user_id = ?", Integer.class, userId));
        assertEquals(otherId, jdbc.queryForObject(
                "SELECT user_id FROM auth.user_roles WHERE role_id = ?", UUID.class, roleId));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM auth.roles WHERE name IN ('TEST_READER', 'TEST_WRITER')", Integer.class));
    }
}
