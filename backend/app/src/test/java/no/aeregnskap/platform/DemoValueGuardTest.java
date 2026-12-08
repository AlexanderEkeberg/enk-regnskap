package no.aeregnskap.platform;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Appen skal nekte å starte i produksjon med demo-verdier. */
class DemoValueGuardTest {

    private final List<DemoValue> demo = List.of(
        new DemoValue("TOTP_ENCRYPTION_KEY", true, "lag ekte nøkkel"),
        new DemoValue("NOE_ANNET", false, "-"));

    @Test
    void stopperIProduksjon() {
        assertThatThrownBy(() -> new DemoValueGuard(demo, "prod").afterSingletonsInstantiated())
            .hasMessageContaining("TOTP_ENCRYPTION_KEY").hasMessageNotContaining("NOE_ANNET");
    }

    @Test
    void tillattLokalt() {
        assertThatCode(() -> new DemoValueGuard(demo, "local").afterSingletonsInstantiated()).doesNotThrowAnyException();
    }

    @Test
    void produksjonUtenDemoVerdierStarter() {
        assertThatCode(() -> new DemoValueGuard(List.of(new DemoValue("X", false, "-")), "prod").afterSingletonsInstantiated())
            .doesNotThrowAnyException();
    }
}
