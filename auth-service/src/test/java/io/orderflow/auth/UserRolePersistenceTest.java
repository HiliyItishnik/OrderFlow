package io.orderflow.auth;

import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.orderflow.auth.entity.Role;
import io.orderflow.auth.entity.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Transactional
class UserRolePersistenceTest {
    @Autowired
    private EntityManager em;

    @Test
    void persistsUserAndUpdatesOnlyModificationTime() {
        User user = new User(" Buyer@Example.org ", "test-hash");
        em.persist(user);
        flushAndClear();

        User saved = em.find(User.class, user.getId());
        assertEquals("buyer@example.org", saved.getEmail());
        assertEquals("test-hash", saved.getPasswordHash());
        assertTrue(saved.isEnabled());
        assertNotNull(saved.getCreatedAt());
        assertEquals(saved.getCreatedAt(), saved.getUpdatedAt());

        saved.setEnabled(false);
        flushAndClear();
        User disabled = em.find(User.class, user.getId());
        assertFalse(disabled.isEnabled());
        assertEquals(saved.getCreatedAt(), disabled.getCreatedAt());
        assertTrue(disabled.getUpdatedAt().isAfter(disabled.getCreatedAt()));
    }

    @Test
    void loadsRolesLazilyAndRevokesOnlyTheSelectedRole() {
        Role reader = new Role(" reader ");
        Role writer = new Role("WRITER");
        em.persist(reader);
        em.persist(writer);
        User user = new User("buyer@example.org", "test-hash");
        assertTrue(user.assignRole(reader));
        assertTrue(user.assignRole(writer));
        em.persist(user);
        flushAndClear();

        User saved = em.find(User.class, user.getId());
        assertFalse(em.getEntityManagerFactory().getPersistenceUnitUtil().isLoaded(saved, "roles"));
        assertEquals("READER", em.find(Role.class, reader.getId()).getName());
        assertEquals(Set.of(reader, writer), saved.getRoles());
        assertFalse(saved.assignRole(reader));
        assertTrue(saved.revokeRole(reader));
        flushAndClear();

        assertEquals(Set.of(writer), em.find(User.class, user.getId()).getRoles());
        assertNotNull(em.find(Role.class, reader.getId()));
    }

    @Test
    void deletingOneUserPreservesSharedRoleAndOtherUser() {
        Role role = new Role("READER");
        em.persist(role);
        User first = new User("first@example.org", "test-hash");
        User second = new User("second@example.org", "test-hash");
        first.assignRole(role);
        second.assignRole(role);
        em.persist(first);
        em.persist(second);
        flushAndClear();

        em.remove(em.find(User.class, first.getId()));
        flushAndClear();

        assertEquals(Set.of(role), em.find(User.class, second.getId()).getRoles());
    }

    @Test
    void excludesPasswordHashFromJson(@Autowired ObjectMapper mapper) throws Exception {
        String json = mapper.writeValueAsString(new User("buyer@example.org", "test-hash"));
        assertFalse(json.contains("test-hash"));
    }

    private void flushAndClear() {
        em.flush();
        em.clear();
    }
}
