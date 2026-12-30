package dev.jotaeme.branchhub.application.security.usecase;

import dev.jotaeme.branchhub.application.security.exception.RefreshRejectedException;
import dev.jotaeme.branchhub.application.security.model.AuthResult;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal.Reason;
import dev.jotaeme.branchhub.application.security.model.RefreshResult;
import dev.jotaeme.branchhub.application.security.model.RefreshTokenCommand;
import dev.jotaeme.branchhub.application.security.model.UserAccount;
import dev.jotaeme.branchhub.application.security.port.RefreshSessionPort;
import dev.jotaeme.branchhub.application.security.port.TokenProviderPort;

import java.util.Objects;

public class RefreshTokenUseCase {
    private final TokenProviderPort tokenProviderPort;
    private final RefreshSessionPort refreshSessionPort;

    public RefreshTokenUseCase(TokenProviderPort tokenProviderPort, RefreshSessionPort refreshSessionPort) {
        this.tokenProviderPort = Objects.requireNonNull(tokenProviderPort);
        this.refreshSessionPort = Objects.requireNonNull(refreshSessionPort);
    }

    public RefreshResult execute(RefreshTokenCommand command) {
        if (command == null || command.refreshToken() == null || command.refreshToken().isBlank()) {
            throw new RefreshRejectedException("Refresh token is required", Reason.MISSING);
        }

        // Throwing is safe here: the port has already committed any revocation.
        RefreshRenewal renewal = refreshSessionPort.renew(command.refreshToken());
        if (!renewal.isAccepted()) {
            throw new RefreshRejectedException("Invalid or expired refresh token", renewal.reason());
        }

        UserAccount account = renewal.account();
        String accessToken = tokenProviderPort.issueAccessToken(account.id().toString(), account.roles());
        return new RefreshResult(new AuthResult(accessToken, renewal.refreshToken()), renewal.reason());
    }
}
