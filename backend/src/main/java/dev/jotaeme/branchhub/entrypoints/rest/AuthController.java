package dev.jotaeme.branchhub.entrypoints.rest;

import dev.jotaeme.branchhub.application.security.exception.RefreshRejectedException;
import dev.jotaeme.branchhub.application.security.model.AuthResult;
import dev.jotaeme.branchhub.application.security.model.AuthenticateCommand;
import dev.jotaeme.branchhub.application.security.model.IssuedRefreshToken;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal.Reason;
import dev.jotaeme.branchhub.application.security.model.RefreshResult;
import dev.jotaeme.branchhub.application.security.model.RefreshTokenCommand;
import dev.jotaeme.branchhub.application.security.usecase.AuthenticateUserUseCase;
import dev.jotaeme.branchhub.application.security.usecase.LogoutUseCase;
import dev.jotaeme.branchhub.application.security.usecase.RefreshTokenUseCase;
import dev.jotaeme.branchhub.infrastructure.observability.AppMetrics;
import dev.jotaeme.branchhub.infrastructure.security.JwtProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import io.micrometer.core.instrument.Timer;
import dev.jotaeme.branchhub.entrypoints.rest.dto.LoginRequest;
import dev.jotaeme.branchhub.entrypoints.rest.dto.LoginResponse;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private static final String REFRESH_AUTH_USE_CASE = "refresh_token";
    private final AuthenticateUserUseCase authenticateUserUseCase;
    private final RefreshTokenUseCase refreshTokenUseCase;
    private final LogoutUseCase logoutUseCase;
    private final JwtProperties jwtProperties;
    private final AppMetrics appMetrics;
    private final boolean secureCookies;

    public AuthController(
            AuthenticateUserUseCase authenticateUserUseCase,
            RefreshTokenUseCase refreshTokenUseCase,
            LogoutUseCase logoutUseCase,
            JwtProperties jwtProperties,
            AppMetrics appMetrics,
            @Value("${security.cookies.secure:false}") boolean secureCookies) {
        this.authenticateUserUseCase = authenticateUserUseCase;
        this.refreshTokenUseCase = refreshTokenUseCase;
        this.logoutUseCase = logoutUseCase;
        this.jwtProperties = jwtProperties;
        this.appMetrics = appMetrics;
        this.secureCookies = secureCookies;
    }

    @PostMapping("/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request, HttpServletResponse response) {
        Timer.Sample sample = appMetrics.startSample();
        try {
            AuthResult result = authenticateUserUseCase.execute(new AuthenticateCommand(request.username(), request.password()));
            addRefreshCookie(response, result.refreshToken());
            appMetrics.incrementAuthLoginSuccess();
            appMetrics.recordUseCaseDuration(sample, "authenticate_user", "success");
            return new LoginResponse(result.token());
        } catch (RuntimeException exception) {
            appMetrics.incrementAuthLoginFailure(exception.getClass().getSimpleName());
            appMetrics.recordUseCaseDuration(sample, "authenticate_user", "failure");
            throw exception;
        }
    }

    @PostMapping("/refresh")
    public LoginResponse refresh(
            HttpServletRequest request,
            HttpServletResponse response) {
        Timer.Sample sample = appMetrics.startSample();
        try {
            String refreshToken = extractRefreshTokenFromCookies(request);
            RefreshResult result = refreshTokenUseCase.execute(new RefreshTokenCommand(refreshToken));
            addRefreshCookie(response, result.tokens().refreshToken());
            appMetrics.incrementAuthRefresh("success", tag(result.reason()));
            appMetrics.recordUseCaseDuration(sample, REFRESH_AUTH_USE_CASE, "success");
            return new LoginResponse(result.tokens().token());
        } catch (RefreshRejectedException exception) {
            clearRefreshCookie(response);
            appMetrics.incrementAuthRefresh("failure", tag(exception.reason()));
            appMetrics.recordUseCaseDuration(sample, REFRESH_AUTH_USE_CASE, "failure");
            throw exception;
        } catch (RuntimeException exception) {
            appMetrics.recordUseCaseDuration(sample, REFRESH_AUTH_USE_CASE, "failure");
            throw exception;
        }
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request, HttpServletResponse response) {
        clearRefreshCookie(response);
        logoutUseCase.execute(extractRefreshTokenFromCookies(request));
        return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
    }

    private void addRefreshCookie(HttpServletResponse response, IssuedRefreshToken refreshToken) {
        ResponseCookie cookie = ResponseCookie.from(jwtProperties.refreshCookieName(), refreshToken.value())
                .httpOnly(true)
                .secure(secureCookies)
                .sameSite("Lax")
                .path("/api/v1/auth")
                .maxAge(Duration.between(Instant.now(), refreshToken.expiresAt()))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void clearRefreshCookie(HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(jwtProperties.refreshCookieName(), "")
                .httpOnly(true)
                .secure(secureCookies)
                .sameSite("Lax")
                .path("/api/v1/auth")
                .maxAge(0)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private static String tag(Reason reason) {
        return reason.name().toLowerCase(Locale.ROOT);
    }

    private String extractRefreshTokenFromCookies(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (jwtProperties.refreshCookieName().equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
