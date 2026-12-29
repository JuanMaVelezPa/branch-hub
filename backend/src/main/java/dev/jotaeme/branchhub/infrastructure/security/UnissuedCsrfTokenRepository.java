package dev.jotaeme.branchhub.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.DefaultCsrfToken;

import java.util.UUID;

/**
 * Never hands out its tokens, so every request that needs a CSRF token is rejected.
 *
 * <p>The API decides by origin and has no legitimate use for a token. The default repository would
 * also open an HTTP session for each rejected request, and this API is stateless.
 */
public final class UnissuedCsrfTokenRepository implements CsrfTokenRepository {

    @Override
    public CsrfToken generateToken(HttpServletRequest request) {
        return new DefaultCsrfToken("X-CSRF-TOKEN", "_csrf", UUID.randomUUID().toString());
    }

    @Override
    public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
        // Nothing to save: no client ever receives the token
    }

    @Override
    public CsrfToken loadToken(HttpServletRequest request) {
        return null;
    }
}
