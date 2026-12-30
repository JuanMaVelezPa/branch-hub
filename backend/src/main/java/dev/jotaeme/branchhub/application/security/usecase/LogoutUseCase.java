package dev.jotaeme.branchhub.application.security.usecase;

import dev.jotaeme.branchhub.application.security.port.RefreshSessionPort;

import java.util.Objects;

public class LogoutUseCase {
    private final RefreshSessionPort refreshSessionPort;

    public LogoutUseCase(RefreshSessionPort refreshSessionPort) {
        this.refreshSessionPort = Objects.requireNonNull(refreshSessionPort);
    }

    /** Logging out without a session, or with an unknown token, is not an error. */
    public void execute(String refreshToken) {
        if (refreshToken != null && !refreshToken.isBlank()) {
            refreshSessionPort.revoke(refreshToken);
        }
    }
}
