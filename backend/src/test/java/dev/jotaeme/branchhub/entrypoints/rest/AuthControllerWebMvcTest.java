package dev.jotaeme.branchhub.entrypoints.rest;

import dev.jotaeme.branchhub.support.AbstractPostgresIntegrationTest;
import dev.jotaeme.branchhub.application.security.model.AuthResult;
import dev.jotaeme.branchhub.application.security.model.IssuedRefreshToken;
import dev.jotaeme.branchhub.application.security.model.RefreshRenewal.Reason;
import dev.jotaeme.branchhub.application.security.model.RefreshResult;
import dev.jotaeme.branchhub.application.security.usecase.AuthenticateUserUseCase;
import dev.jotaeme.branchhub.application.security.usecase.RefreshTokenUseCase;
import dev.jotaeme.branchhub.application.security.exception.RefreshRejectedException;
import dev.jotaeme.branchhub.application.common.exception.UnprocessableEntityException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@AutoConfigureMockMvc
class AuthControllerWebMvcTest extends AbstractPostgresIntegrationTest {
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuthenticateUserUseCase authenticateUserUseCase;
    @MockitoBean
    private RefreshTokenUseCase refreshTokenUseCase;

    @Test
    void shouldLoginSuccessfullyWithValidPayload() throws Exception {
        Mockito.when(authenticateUserUseCase.execute(Mockito.any()))
                .thenReturn(new AuthResult("jwt-token", issued("refresh-token")));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"admin",
                                  "password":"admin123"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value("jwt-token"))
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists(HttpHeaders.SET_COOKIE));
    }

    @Test
    void shouldReturnBadRequestForInvalidPayload() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"",
                                  "password":""
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.title").value("Bad Request"))
                .andExpect(jsonPath("$.detail").value("Validation failed for one or more fields"))
                .andExpect(jsonPath("$.errors").isArray())
                .andExpect(jsonPath("$.errors[0].field").exists())
                .andExpect(jsonPath("$.errors[0].message").exists());
        verify(authenticateUserUseCase, never()).execute(Mockito.any());
    }

    @Test
    void shouldReturnUnprocessableWhenCredentialsAreInvalid() throws Exception {
        Mockito.when(authenticateUserUseCase.execute(Mockito.any()))
                .thenThrow(new UnprocessableEntityException("Invalid credentials"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "username":"admin",
                                  "password":"wrong"
                                }
                                """))
                .andExpect(status().is(422))
                .andExpect(jsonPath("$.detail").value("Invalid credentials"));
    }

    @Test
    void shouldRefreshAccessTokenWithValidRefreshCookie() throws Exception {
        Mockito.when(refreshTokenUseCase.execute(Mockito.any()))
                .thenReturn(renewed());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new jakarta.servlet.http.Cookie("REFRESH_TOKEN", "old-refresh-token")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value("new-access-token"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().exists(HttpHeaders.SET_COOKIE));
    }

    @Test
    void shouldReturnUnauthorizedWhenRefreshCookieIsMissing() throws Exception {
        Mockito.when(refreshTokenUseCase.execute(Mockito.any()))
                .thenThrow(new RefreshRejectedException("Refresh token is required", Reason.MISSING));

        mockMvc.perform(post("/api/v1/auth/refresh"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.detail").value("Refresh token is required"));
    }

    @Test
    void shouldLogoutWithNoContentAndClearRefreshCookie() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout"))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("REFRESH_TOKEN")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
        verify(refreshTokenUseCase, never()).execute(Mockito.any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"same-site", "cross-site"})
    void shouldRejectCookieRequestsFromAnotherOrigin(String fetchSite) throws Exception {
        for (String path : List.of("/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout")) {
            mockMvc.perform(post(path)
                            .header("Sec-Fetch-Site", fetchSite)
                            .cookie(new jakarta.servlet.http.Cookie("REFRESH_TOKEN", "old-refresh-token")))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.title").value("Forbidden"))
                    // Neither a cleared refresh cookie nor a new session
                    .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
                    .andExpect(result -> assertNull(result.getRequest().getSession(false)));
        }
        verify(authenticateUserUseCase, never()).execute(Mockito.any());
        verify(refreshTokenUseCase, never()).execute(Mockito.any());
    }

    @Test
    void shouldRefreshFromTheSameOrigin() throws Exception {
        Mockito.when(refreshTokenUseCase.execute(Mockito.any()))
                .thenReturn(renewed());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .header("Sec-Fetch-Site", "same-origin")
                        .cookie(new jakarta.servlet.http.Cookie("REFRESH_TOKEN", "old-refresh-token")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").value("new-access-token"));
    }

    private static RefreshResult renewed() {
        return new RefreshResult(new AuthResult("new-access-token", issued("new-refresh-token")), Reason.NONE);
    }

    private static IssuedRefreshToken issued(String value) {
        return new IssuedRefreshToken(value, Instant.now().plusSeconds(60));
    }
}
