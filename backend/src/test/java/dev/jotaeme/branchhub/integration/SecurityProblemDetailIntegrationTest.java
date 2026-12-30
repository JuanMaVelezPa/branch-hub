package dev.jotaeme.branchhub.integration;

import com.jayway.jsonpath.JsonPath;
import dev.jotaeme.branchhub.infrastructure.security.JwtTokenService;
import dev.jotaeme.branchhub.support.AbstractPostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The security filters write these two errors themselves, outside the REST exception handler. */
@AutoConfigureMockMvc
class SecurityProblemDetailIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtTokenService jwtTokenService;

    @Test
    void unauthorizedHasIsoTimestamp() throws Exception {
        ResultActions result = mockMvc.perform(get("/api/v1/branches"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));

        assertProblemWithIsoTimestamp(result, "/api/v1/branches");
    }

    @Test
    void forbiddenHasIsoTimestamp() throws Exception {
        String token = jwtTokenService.issueAccessToken(UUID.randomUUID().toString(), List.of("APP_ADMIN"));

        ResultActions result = mockMvc.perform(get("/api/v1/admin/users")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));

        assertProblemWithIsoTimestamp(result, "/api/v1/admin/users");
    }

    private void assertProblemWithIsoTimestamp(ResultActions result, String instance) throws Exception {
        String body = result
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.instance").value(instance))
                .andExpect(jsonPath("$.timestamp").isString())
                .andReturn().getResponse().getContentAsString();

        String timestamp = JsonPath.read(body, "$.timestamp");
        assertThat(Instant.parse(timestamp)).isCloseTo(Instant.now(), within(Duration.ofMinutes(1)));
    }
}
