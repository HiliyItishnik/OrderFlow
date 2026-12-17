package io.orderflow.auth.login;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import io.orderflow.auth.entity.RefreshSession;
import io.orderflow.auth.entity.User;
import io.orderflow.auth.repository.RefreshSessionRepository;
import io.orderflow.auth.repository.UserRepository;
import io.orderflow.common.web.ApiException;
import io.orderflow.common.web.ApiProblemType;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RefreshSessionService {
    private static final ApiProblemType INVALID_REFRESH_TOKEN =
            new ApiProblemType("INVALID_REFRESH_TOKEN", HttpStatus.UNAUTHORIZED, "Invalid refresh token");

    private final RefreshSessionRepository sessions;
    private final UserRepository users;
    private final JwtTokenService tokens;
    private final TransactionTemplate transactions;

    public RefreshSessionService(RefreshSessionRepository sessions, UserRepository users, JwtTokenService tokens,
            TransactionTemplate transactions) {
        this.sessions = sessions;
        this.users = users;
        this.tokens = tokens;
        this.transactions = transactions;
    }

    @Transactional
    public TokenResponse open(UUID userId) {
        var user = users.findById(userId).filter(User::isEnabled).orElseThrow(LoginService::invalidCredentials);
        Instant now = Instant.now();
        sessions.deleteExpired(user.getId(), now);
        var session = sessions.save(new RefreshSession(user.getId(), tokens.refreshExpiry(now)));
        return issue(user, session, now);
    }

    public TokenResponse refresh(String raw) {
        var claims = tokens.verifyRefresh(raw).orElseThrow(RefreshSessionService::invalidToken);
        // Commit any replay revocation before reporting the failure to the client.
        var result = transactions.execute(status -> rotate(claims, raw));
        return result.orElseThrow(RefreshSessionService::invalidToken);
    }

    public void logout(String raw) {
        // A concurrent rotation may have replaced the token. Revoke the signed session, not just its last token.
        tokens.verifyRefresh(raw).ifPresent(claims -> transactions.executeWithoutResult(status ->
                sessions.findByIdAndUserId(claims.sessionId(), claims.userId()).ifPresent(sessions::delete)));
    }

    private Optional<TokenResponse> rotate(JwtTokenService.RefreshClaims claims, String raw) {
        var session = sessions.findByIdAndUserId(claims.sessionId(), claims.userId()).orElse(null);
        if (session == null) {
            return Optional.empty();
        }
        Instant now = Instant.now();
        if (!session.getTokenId().equals(claims.tokenId()) || !session.matchesToken(raw)
                || !session.getExpiresAt().isAfter(now)) {
            sessions.delete(session);
            return Optional.empty();
        }
        var user = users.findById(claims.userId()).filter(User::isEnabled);
        if (user.isEmpty()) {
            sessions.delete(session);
            return Optional.empty();
        }
        session.rotate(tokens.refreshExpiry(now));
        return Optional.of(issue(user.get(), session, now));
    }

    private TokenResponse issue(User user, RefreshSession session, Instant now) {
        var pair = tokens.issue(user, session, now);
        session.bindToken(pair.refreshToken());
        return pair;
    }

    private static ApiException invalidToken() {
        return new ApiException(INVALID_REFRESH_TOKEN, "Сеанс недействителен. Войдите снова.");
    }
}
