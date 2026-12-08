package no.aeregnskap.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import no.aeregnskap.PostgresIntegrationTest;

import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class ErrorObservabilityTest extends PostgresIntegrationTest {

    @Autowired
    UnexpectedErrorAdvice advice;

    @Autowired
    ErrorReporter reporter;

    @Test
    void sammeFeilkodeIRapportJsonLoggOgApiUtenRaFeildata(CapturedOutput output) throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new FailingController()).setControllerAdvice(advice).build();
        var response = mvc.perform(get("/test/feil")).andExpect(status().isInternalServerError()).andReturn().getResponse();
        var json = JsonMapper.builder().build();
        var result = json.readTree(response.getContentAsString());
        String id = result.path("errorId").asString();

        assertThat(id).matches("[0-9a-f-]{36}");
        assertThat(result.path("code").asString()).isEqualTo("UNEXPECTED_ERROR");
        assertThat(((DemoErrorReporter) reporter).find(id)).hasValueSatisfying(report -> {
            assertThat(report.component()).isEqualTo("WEB");
            assertThat(report.type()).isEqualTo("IllegalStateException");
            assertThat(report.toString()).doesNotContain(FailingController.SECRET);
        });
        assertThat(response.getContentAsString()).doesNotContain(FailingController.SECRET);
        assertThat(output.getOut()).doesNotContain(FailingController.SECRET);
        String line = output.getOut().lines().filter(entry -> entry.contains(id)).findFirst().orElseThrow();
        var log = json.readTree(line);
        assertThat(log.path("error_id").asString()).isEqualTo(id);
        assertThat(log.path("component").asString()).isEqualTo("WEB");
    }

    @RestController
    static class FailingController {
        static final String SECRET = "test-verdi-som-aldri-skal-logges";

        @GetMapping("/test/feil")
        String fail() {
            throw new IllegalStateException(SECRET);
        }
    }
}
