package com.antang;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:antang-test;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class GlucoseApiTest {
    private static final String ACCOUNTS = "/api/v1/accounts";
    private static final String READINGS = "/api/v1/glucose-readings";

    @Autowired MockMvc http;
    @Autowired ObjectMapper json;

    @Test
    void recordsBelongToTheirAccountAndSummariesRespectTheWindow() throws Exception {
        String first = register("first_patient");
        String second = register("second_patient");
        OffsetDateTime yesterday = OffsetDateTime.now(ZoneOffset.UTC).minusDays(1);
        String id = body(record(first, 105, yesterday).andExpect(status().isCreated())).get("id").asText();
        record(first, 112, yesterday).andExpect(status().isCreated());
        record(first, 170, yesterday.minusDays(30)).andExpect(status().isCreated());
        record(first, 100, yesterday.plusDays(2)).andExpect(status().isBadRequest());

        http.perform(get(READINGS).header(HttpHeaders.AUTHORIZATION, second))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        http.perform(delete(READINGS + "/" + id).header(HttpHeaders.AUTHORIZATION, second))
                .andExpect(status().isNotFound());
        http.perform(get(READINGS).header(HttpHeaders.AUTHORIZATION, first))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)));
        http.perform(get(READINGS + "/summary").header(HttpHeaders.AUTHORIZATION, first))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.count").value(2))
                .andExpect(jsonPath("$.average_mg_dl").value(108.5))
                .andExpect(jsonPath("$.minimum_mg_dl").value(105))
                .andExpect(jsonPath("$.maximum_mg_dl").value(112));
        http.perform(get(READINGS + "/summary").param("days", "91").header(HttpHeaders.AUTHORIZATION, first))
                .andExpect(status().isBadRequest());
        http.perform(delete(READINGS + "/" + id).header(HttpHeaders.AUTHORIZATION, first))
                .andExpect(status().isNoContent());
        http.perform(get(READINGS).header(HttpHeaders.AUTHORIZATION, first))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void loginIsCaseInsensitiveAndLogoutRevokesTheCurrentSession() throws Exception {
        register("Login_User");
        http.perform(post(ACCOUNTS).contentType(APPLICATION_JSON).content(credentials("login_user")))
                .andExpect(status().isConflict());
        String token = "Bearer " + body(http.perform(post(ACCOUNTS + "/sessions")
                .contentType(APPLICATION_JSON).content(credentials("LOGIN_USER")))
                .andExpect(status().isOk())).get("access_token").asText();
        http.perform(get(READINGS + "/summary").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.count").value(0));
        http.perform(delete(ACCOUNTS + "/sessions/current").header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isNoContent());
        http.perform(get(READINGS).header(HttpHeaders.AUTHORIZATION, token))
                .andExpect(status().isUnauthorized());
    }

    private String register(String username) throws Exception {
        return "Bearer " + body(http.perform(post(ACCOUNTS).contentType(APPLICATION_JSON)
                .content(credentials(username))).andExpect(status().isCreated())).get("access_token").asText();
    }

    private ResultActions record(String authorization, int value, OffsetDateTime time) throws Exception {
        return http.perform(post(READINGS).header(HttpHeaders.AUTHORIZATION, authorization)
                .contentType(APPLICATION_JSON)
                .content("""
                        {"value_mg_dl": %d, "measured_at": "%s"}
                        """.formatted(value, time)));
    }

    private static String credentials(String username) {
        return """
                {"username": "%s", "password": "integration-test-password"}
                """.formatted(username);
    }

    private JsonNode body(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsByteArray());
    }
}
