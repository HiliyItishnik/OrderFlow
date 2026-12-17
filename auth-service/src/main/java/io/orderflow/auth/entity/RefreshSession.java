package io.orderflow.auth.entity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "refresh_sessions", schema = "auth")
public class RefreshSession {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "token_id", nullable = false, unique = true)
    private UUID tokenId;

    @Column(name = "token_hash", length = 64)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    protected RefreshSession() {
    }

    public RefreshSession(UUID userId, Instant expiresAt) {
        this.userId = userId;
        rotate(expiresAt);
    }

    public void rotate(Instant expiresAt) {
        tokenId = UUID.randomUUID();
        tokenHash = null;
        this.expiresAt = expiresAt;
    }

    public void bindToken(String token) {
        if (tokenHash != null) {
            throw new IllegalStateException("Refresh token already assigned");
        }
        tokenHash = HexFormat.of().formatHex(digest(token));
    }

    public boolean matchesToken(String token) {
        return tokenHash != null && MessageDigest.isEqual(HexFormat.of().parseHex(tokenHash), digest(token));
    }

    private static byte[] digest(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getTokenId() {
        return tokenId;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
