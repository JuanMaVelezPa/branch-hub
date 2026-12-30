package dev.jotaeme.branchhub.application.security.model;

import java.util.Objects;

/**
 * Outcome of a renewal attempt. {@code account} and {@code refreshToken} are only set when it was
 * accepted.
 */
public record RefreshRenewal(Reason reason, UserAccount account, IssuedRefreshToken refreshToken) {

    public enum Reason {
        /** Accepted: first use of the token. */
        NONE,
        /** Accepted: the token was already used, but within the reuse margin. */
        GRACE,
        /** The request had no token. Set before reaching the port, which never returns it. */
        MISSING,
        UNKNOWN,
        REVOKED,
        EXPIRED,
        DISABLED,
        REUSED
    }

    public static RefreshRenewal accepted(Reason reason, UserAccount account, IssuedRefreshToken refreshToken) {
        return new RefreshRenewal(
                reason, Objects.requireNonNull(account), Objects.requireNonNull(refreshToken));
    }

    public static RefreshRenewal rejected(Reason reason) {
        return new RefreshRenewal(reason, null, null);
    }

    public boolean isAccepted() {
        return refreshToken != null;
    }
}
