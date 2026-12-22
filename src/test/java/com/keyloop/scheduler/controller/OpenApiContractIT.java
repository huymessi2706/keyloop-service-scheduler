package com.keyloop.scheduler.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

import com.keyloop.scheduler.TestcontainersConfiguration;

/**
 * The API contract is generated from the code and committed as docs/openapi.yaml for people (and tools) who read it
 * without running anything. This test fails when the two differ, so the committed contract cannot go stale.
 * To refresh it after an intentional API change: {@code mvn verify -Dit.test=OpenApiContractIT -Dopenapi.update=true}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OpenApiContractIT {

    private static final Path COMMITTED = Path.of("docs", "openapi.yaml");

    @Autowired MockMvc mvc;

    private static String normalised(String text) {
        return text.replace("\r\n", "\n").stripTrailing() + "\n";
    }

    @Test
    void theCommittedContractMatchesWhatTheApplicationGenerates() throws Exception {
        String generated = normalised(mvc.perform(get("/v3/api-docs.yaml")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));

        if (Boolean.getBoolean("openapi.update")) {
            Files.writeString(COMMITTED, generated, StandardCharsets.UTF_8);
        }

        assertThat(COMMITTED).as("docs/openapi.yaml, generate it with -Dopenapi.update=true").exists();
        assertThat(normalised(Files.readString(COMMITTED, StandardCharsets.UTF_8)))
                .as("docs/openapi.yaml is out of date; run with -Dopenapi.update=true and commit the result")
                .isEqualTo(generated);
    }

    @Test
    void theContractDescribesEveryEndpointAndTheErrorsItCanReturn() throws Exception {
        String api = mvc.perform(get("/v3/api-docs.yaml")).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertThat(api).contains("/api/v1/availability:", "/api/v1/appointments:", "/api/v1/appointments/{id}:")
                .contains("Idempotency-Key", "\"409\":", "\"422\":", "\"403\":");
    }

    @Test
    void theSwaggerUiIsServed() throws Exception {
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }
}
