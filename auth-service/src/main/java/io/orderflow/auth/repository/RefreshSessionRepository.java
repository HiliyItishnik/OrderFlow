package io.orderflow.auth.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.orderflow.auth.entity.RefreshSession;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface RefreshSessionRepository extends JpaRepository<RefreshSession, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<RefreshSession> findByIdAndUserId(UUID id, UUID userId);

    @Modifying
    @Query("delete from RefreshSession s where s.userId = :userId and s.expiresAt <= :now")
    int deleteExpired(UUID userId, Instant now);
}
