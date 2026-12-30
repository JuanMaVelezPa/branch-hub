package dev.jotaeme.branchhub.application.security.model;

import java.time.Instant;

/**
 * A new refresh token in clear text. It only exists here and in the cookie: storage keeps its hash.
 */
public record IssuedRefreshToken(String value, Instant expiresAt) {

    @Override
    public String toString() {
        return "IssuedRefreshToken[value=***, expiresAt=" + expiresAt + "]";
    }
}
