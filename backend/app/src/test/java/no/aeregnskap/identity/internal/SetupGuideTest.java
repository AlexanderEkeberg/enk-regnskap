package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

class SetupGuideTest extends BusinessTestSupport {
    private static final String URL = "/api/v1/company/setup-guide";

    @Test
    void lagrerFremdriftMedVersjonOgForetaksskille() throws Exception {
        var owner = approvedOwner().api();
        var other = approvedOwner().api();
        assertThat(owner.get(URL).json().get("status").asString()).isEqualTo("NEW");
        var saved = owner.put(URL, Map.of("status", "PAUSED", "step", 2, "version", 0));
        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.json().get("version").asInt()).isEqualTo(1);
        assertThat(owner.get(URL).json().get("step").asInt()).isEqualTo(2);
        assertThat(other.get(URL).json().get("status").asString()).isEqualTo("NEW");
        assertThat(owner.put(URL, Map.of("status", "ACTIVE", "step", 1, "version", 0)).code()).isEqualTo("STALE_VERSION");
        assertThat(owner.put(URL, Map.of("status", "DONE", "step", 3, "version", 1)).status()).isEqualTo(200);
    }
}
