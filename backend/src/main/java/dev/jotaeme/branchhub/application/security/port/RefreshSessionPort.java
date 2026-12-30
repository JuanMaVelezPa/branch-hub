package dev.jotaeme.branchhub.application.security.port;

import dev.jotaeme.branchhub.application.security.model.IssuedRefreshToken;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal;

import java.util.UUID;

/**
 * Login sessions kept on the server, renewed with single-use refresh tokens.
 */
public interface RefreshSessionPort {
    /**
     * Starts a session for a login and returns its first token. Also deletes every expired session.
     */
    IssuedRefreshToken open(UUID userId);

    /**
     * Exchanges a token for a new one. A rejected token is reported in the result and never thrown:
     * an exception would roll back the revocation that reuse or a disabled account causes.
     */
    RefreshRenewal renew(String refreshToken);

    /**
     * Closes the session of the token because of a logout. An unknown token is ignored.
     */
    void revoke(String refreshToken);
}
