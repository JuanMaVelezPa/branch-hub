package dev.jotaeme.branchhub.application.security.usecase;

import dev.jotaeme.branchhub.application.security.exception.RefreshRejectedException;
import dev.jotaeme.branchhub.application.security.model.IssuedRefreshToken;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal.Reason;
import dev.jotaeme.branchhub.application.security.model.RefreshTokenCommand;
import dev.jotaeme.branchhub.application.security.model.UserAccount;
import dev.jotaeme.branchhub.application.security.port.RefreshSessionPort;
import dev.jotaeme.branchhub.application.security.port.TokenProviderPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RefreshTokenUseCaseTest {
    private static final UserAccount ACCOUNT = new UserAccount(
            UUID.fromString("00000000-0000-0000-0000-000000000002"), List.of("APP_ADMIN"), true);

    private final TokenProviderPort tokenProvider = mock(TokenProviderPort.class);
    private final RefreshSessionPort sessions = mock(RefreshSessionPort.class);
    private final RefreshTokenUseCase useCase = new RefreshTokenUseCase(tokenProvider, sessions);

    @ParameterizedTest
    @EnumSource(value = Reason.class, names = {"NONE", "GRACE"})
    void shouldIssueNewTokensWhenTheRenewalIsAccepted(Reason reason) {
        var issued = new IssuedRefreshToken("new-refresh-token", Instant.now().plusSeconds(60));
        when(sessions.renew("refresh-token")).thenReturn(RefreshRenewal.accepted(reason, ACCOUNT, issued));
        when(tokenProvider.issueAccessToken(ACCOUNT.id().toString(), ACCOUNT.roles())).thenReturn("new-access-token");

        var result = useCase.execute(new RefreshTokenCommand("refresh-token"));

        assertEquals("new-access-token", result.tokens().token());
        assertEquals(issued, result.tokens().refreshToken());
        assertEquals(reason, result.reason());
    }

    @Test
    void shouldFailWhenRefreshTokenIsMissing() {
        var exception = assertThrows(
                RefreshRejectedException.class, () -> useCase.execute(new RefreshTokenCommand("")));

        assertEquals("Refresh token is required", exception.getMessage());
        assertEquals(Reason.MISSING, exception.reason());
        verifyNoInteractions(sessions);
    }

    @ParameterizedTest
    @EnumSource(value = Reason.class, names = {"UNKNOWN", "REVOKED", "EXPIRED", "DISABLED", "REUSED"})
    void shouldGiveTheSameMessageForEveryRejection(Reason reason) {
        when(sessions.renew("bad-token")).thenReturn(RefreshRenewal.rejected(reason));

        var exception = assertThrows(
                RefreshRejectedException.class, () -> useCase.execute(new RefreshTokenCommand("bad-token")));

        assertEquals("Invalid or expired refresh token", exception.getMessage());
        assertEquals(reason, exception.reason());
        verifyNoInteractions(tokenProvider);
    }
}
