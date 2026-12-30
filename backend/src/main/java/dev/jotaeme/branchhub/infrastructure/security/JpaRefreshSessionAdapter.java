package dev.jotaeme.branchhub.infrastructure.security;

import dev.jotaeme.branchhub.application.security.model.IssuedRefreshToken;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal.Reason;
import dev.jotaeme.branchhub.application.security.model.UserAccount;
import dev.jotaeme.branchhub.application.security.port.RefreshSessionPort;
import dev.jotaeme.branchhub.application.security.port.UserDirectoryPort;
import dev.jotaeme.branchhub.infrastructure.persistence.iam.IamRefreshSessionJpaEntity;
import dev.jotaeme.branchhub.infrastructure.persistence.iam.IamRefreshSessionRepository;
import dev.jotaeme.branchhub.infrastructure.persistence.iam.IamRefreshTokenJpaEntity;
import dev.jotaeme.branchhub.infrastructure.persistence.iam.IamRefreshTokenRepository;
import dev.jotaeme.branchhub.infrastructure.persistence.iam.RefreshSessionRevokedReason;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Component
public class JpaRefreshSessionAdapter implements RefreshSessionPort {
    private static final Logger log = LoggerFactory.getLogger(JpaRefreshSessionAdapter.class);
    private static final int TOKEN_BYTES = 32;

    private final IamRefreshSessionRepository sessions;
    private final IamRefreshTokenRepository tokens;
    private final UserDirectoryPort userDirectory;
    private final JwtProperties properties;
    private final SecureRandom random = new SecureRandom();

    public JpaRefreshSessionAdapter(
            IamRefreshSessionRepository sessions,
            IamRefreshTokenRepository tokens,
            UserDirectoryPort userDirectory,
            JwtProperties properties) {
        this.sessions = sessions;
        this.tokens = tokens;
        this.userDirectory = userDirectory;
        this.properties = properties;
    }

    @Override
    @Transactional
    public IssuedRefreshToken open(UUID userId) {
        Instant now = Instant.now();
        sessions.deleteExpired(now);
        var session = sessions.save(new IamRefreshSessionJpaEntity(
                UUID.randomUUID(), userId, now, now.plusSeconds(properties.refreshSessionMaxSeconds())));
        return issueToken(session, now);
    }

    /** The order of the checks is part of the contract: the first one that matches decides. */
    @Override
    @Transactional
    public RefreshRenewal renew(String refreshToken) {
        String hash = hash(refreshToken);
        var session = lockSessionOf(hash).orElse(null);
        if (session == null) {
            return RefreshRenewal.rejected(Reason.UNKNOWN);
        }
        // Read after the lock, so a renewal that waited sees what the previous one wrote.
        var token = tokens.findByTokenHash(hash).orElseThrow();
        Instant now = Instant.now();

        if (session.isRevoked()) {
            return RefreshRenewal.rejected(Reason.REVOKED);
        }
        if (!token.getExpiresAt().isAfter(now) || !session.getExpiresAt().isAfter(now)) {
            return RefreshRenewal.rejected(Reason.EXPIRED);
        }
        Optional<UserAccount> account = userDirectory.findById(session.getUserId()).filter(UserAccount::enabled);
        if (account.isEmpty()) {
            session.revoke(RefreshSessionRevokedReason.USER_DISABLED, now);
            return RefreshRenewal.rejected(Reason.DISABLED);
        }
        if (token.getUsedAt() == null) {
            token.markUsed(now);
            return RefreshRenewal.accepted(Reason.NONE, account.get(), issueToken(session, now));
        }
        if (token.getUsedAt().plusSeconds(properties.refreshReuseGraceSeconds()).isBefore(now)) {
            session.revoke(RefreshSessionRevokedReason.REUSE, now);
            log.warn("Refresh token reused, session revoked. sessionId={} userId={}",
                    session.getId(), session.getUserId());
            return RefreshRenewal.rejected(Reason.REUSED);
        }
        return RefreshRenewal.accepted(Reason.GRACE, account.get(), issueToken(session, now));
    }

    @Override
    @Transactional
    public void revoke(String refreshToken) {
        lockSessionOf(hash(refreshToken))
                .filter(session -> !session.isRevoked())
                .ifPresent(session -> session.revoke(RefreshSessionRevokedReason.LOGOUT, Instant.now()));
    }

    private Optional<IamRefreshSessionJpaEntity> lockSessionOf(String tokenHash) {
        return tokens.findSessionIdByTokenHash(tokenHash).flatMap(sessions::findByIdForUpdate);
    }

    private IssuedRefreshToken issueToken(IamRefreshSessionJpaEntity session, Instant now) {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant expiresAt = now.plusSeconds(properties.refreshExpirationSeconds());
        if (expiresAt.isAfter(session.getExpiresAt())) {
            expiresAt = session.getExpiresAt();
        }
        tokens.save(new IamRefreshTokenJpaEntity(UUID.randomUUID(), session.getId(), hash(value), now, expiresAt));
        return new IssuedRefreshToken(value, expiresAt);
    }

    private static String hash(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }
}
