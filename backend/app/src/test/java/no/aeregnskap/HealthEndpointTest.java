package no.aeregnskap;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Starter hele appen mot en ekte PostgreSQL i Docker (Testcontainers), kjører Flyway,
 * og sjekker at helsesjekken er åpen mens alt annet er stengt.
 */
class HealthEndpointTest extends PostgresIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Test
    void helsesjekkenSvarerOk() throws Exception {
        mvc.perform(get("/api/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ok"));
    }

    @Test
    void altAnnetErStengt() throws Exception {
        mvc.perform(get("/api/noe-annet")).andExpect(status().isUnauthorized());
    }
}
