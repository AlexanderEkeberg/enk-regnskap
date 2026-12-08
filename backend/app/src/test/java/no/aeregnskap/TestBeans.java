package no.aeregnskap;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import no.aeregnskap.platform.mail.Mailer;

/** Felles testbønner: en klokke testene styrer, og en e-postfanger. */
@TestConfiguration(proxyBeanMethods = false)
public class TestBeans {

    @Bean
    @Primary
    MutableClock testClock() {
        return new MutableClock();
    }

    @Bean
    @Primary
    CapturingMailer capturingMailer() {
        return new CapturingMailer();
    }

    public static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(start());

        /** Alltid med nanosekunder (som på Linux), så presisjonsfeil mot PostgreSQL oppdages også på Mac. */
        private static Instant start() {
            Instant i = Instant.now();
            return Instant.ofEpochSecond(i.getEpochSecond(), i.getNano() / 1000 * 1000 + 123);
        }

        public void reset() {
            now.set(start());
        }

        public void advance(Duration d) {
            now.updateAndGet(i -> i.plus(d));
        }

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
            return now.get();
        }
    }

    public record Mail(String to, String subject, String text) {
    }

    public static final class CapturingMailer implements Mailer {
        private final List<Mail> sent = new CopyOnWriteArrayList<>();

        private final List<Mailer.Attachment> attachments = new CopyOnWriteArrayList<>();

        @Override
        public void send(String to, String subject, String text) {
            sent.add(new Mail(to, subject, text));
        }

        /** Settes av tester som prøver hva som skjer når e-postserveren er nede */
        public volatile boolean failing;

        @Override
        public void sendRequired(String to, String subject, String text) {
            if (failing) {
                throw new IllegalStateException("E-postserveren svarer ikke");
            }
            send(to, subject, text);
        }

        @Override
        public void sendWithAttachment(String to, String subject, String text, Mailer.Attachment attachment) {
            sent.add(new Mail(to, subject, text));
            attachments.add(attachment);
        }

        public List<Mailer.Attachment> attachments() {
            return attachments;
        }

        public List<Mail> to(String to) {
            return sent.stream().filter(m -> m.to().equals(to)).toList();
        }

        /** Siste 6-sifrede kode sendt til adressen. */
        public String latestCode(String to) {
            List<Mail> mails = to(to);
            for (int i = mails.size() - 1; i >= 0; i--) {
                Matcher m = Pattern.compile("Koden din er: (\\d{6})").matcher(mails.get(i).text());
                if (m.find()) {
                    return m.group(1);
                }
            }
            throw new AssertionError("Ingen kode sendt til " + to);
        }
    }
}
