package no.aeregnskap.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;

class EmailErrorReporterTest {

    private final List<SimpleMailMessage> sent = new ArrayList<>();
    private Instant now = Instant.parse("2026-12-07T01:00:00Z");
    private boolean down;

    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };

    private final EmailErrorReporter reporter = new EmailErrorReporter(new JavaMailSenderImpl() {
        @Override
        public void send(SimpleMailMessage message) {
            if (down) {
                throw new MailSendException("nede");
            }
            sent.add(message);
        }
    }, clock, "app@example.test", "drift@example.test");

    private void error(String id, String type) {
        reporter.report(new ErrorReport(id, now, "WEB", type));
    }

    @Test
    void samlerLikeFeilOgSenderHøystHvertKvarter() {
        reporter.flush();
        assertThat(sent).isEmpty();

        error("kode-1", "IllegalStateException");
        error("kode-2", "IllegalStateException");
        reporter.flush();
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().getTo()).containsExactly("drift@example.test");
        assertThat(sent.getFirst().getSubject()).isEqualTo("Regnskap: 2 feil");
        assertThat(sent.getFirst().getText()).contains("WEB · IllegalStateException", "Antall: 2", "kode-1, kode-2", "07.12.2026 02:00");

        error("kode-3", "NullPointerException");
        reporter.flush();
        assertThat(sent).hasSize(1);
        now = now.plus(EmailErrorReporter.INTERVAL);
        reporter.flush();
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1).getText()).contains("kode-3").doesNotContain("kode-1");
    }

    @Test
    void varselGårIkkeTaptNårEpostserverenErNede() {
        down = true;
        error("kode-1", "IllegalStateException");
        reporter.flush();
        error("kode-2", "IllegalStateException");
        down = false;
        now = now.plus(Duration.ofMinutes(16));
        reporter.flush();
        assertThat(sent).singleElement().satisfies(m -> assertThat(m.getText()).contains("Antall: 2"));
    }

    @Test
    void mangeUlikeFeilBrukerIkkeOppMinnet() {
        for (int i = 0; i < 1000; i++) {
            error("kode-" + i, "Feil" + i);
        }
        reporter.flush();
        assertThat(sent.getFirst().getSubject()).isEqualTo("Regnskap: 1000 feil");
        assertThat(sent.getFirst().getText()).contains("Andre feil").doesNotContain("Feil999");
        assertThat(sent.getFirst().getText().length()).isLessThan(15_000);
    }
}
