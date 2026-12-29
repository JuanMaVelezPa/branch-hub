package dev.jotaeme.branchhub.infrastructure.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;

/**
 * Matches a {@code POST} to the auth endpoints that a browser sends from a page of another origin.
 *
 * <p>These endpoints are the only ones that use a cookie, so they are the only ones exposed to CSRF.
 * {@code SameSite=Lax} stops other sites, but not other subdomains, which count as the same site.
 *
 * <p>Browsers set {@code Sec-Fetch-Site} themselves and scripts cannot change it. A request without
 * the header is not matched: it comes from a client that is not a browser, such as curl or Postman.
 */
public final class CrossOriginAuthRequestMatcher implements RequestMatcher {
    private static final String FETCH_SITE_HEADER = "Sec-Fetch-Site";
    private static final String SAME_ORIGIN = "same-origin";

    private final RequestMatcher authRequests =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/**");

    @Override
    public boolean matches(HttpServletRequest request) {
        String fetchSite = request.getHeader(FETCH_SITE_HEADER);
        return fetchSite != null && !SAME_ORIGIN.equals(fetchSite) && authRequests.matches(request);
    }
}
