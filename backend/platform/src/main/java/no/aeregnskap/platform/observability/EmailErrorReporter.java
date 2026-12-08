package no.aeregnskap.platform.observability;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Sender feil på e-post til driftsansvarlig. Like feil samles, og det går høyst én e-post per kvarter.
 * Innholdet er det samme som i {@link ErrorReport}: kode, tid, komponent og feiltype. Aldri feilmelding,
 * persondata eller regnskapstall. Sender direkte med SMTP, så en feil i utsendingen ikke lager nye rapporter.
 */
class EmailErrorReporter implements ErrorReporter {

    static final Duration INTERVAL = Duration.ofMinutes(15);
    private static final int MAX_GROUPS = 50;
    private static final int MAX_IDS = 3;
    private static final Logger log = LoggerFactory.getLogger(EmailErrorReporter.class);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.of("Europe/Oslo"));

    private static final class Group {
        private int count;
        private Instant last;
        private final List<String> ids = new ArrayList<>();
    }

    private final JavaMailSender sender;
    private final Clock clock;
    private final String from;
    private final String to;
    private Map<String, Group> waiting = new LinkedHashMap<>();
    private Instant nextMail = Instant.MIN;

    EmailErrorReporter(JavaMailSender sender, Clock clock, String from, String to) {
        this.sender = sender;
        this.clock = clock;
        this.from = from;
        this.to = to;
    }

    @Override
    public synchronized void report(ErrorReport report) {
        String key = report.component() + " · " + report.type();
        // Mange ulike feil samtidig skal ikke bruke opp minnet. Alle står uansett i loggen.
        Group group = waiting.computeIfAbsent(waiting.size() < MAX_GROUPS || waiting.containsKey(key) ? key : "Andre feil", k -> new Group());
        group.count++;
        group.last = report.occurredAt();
        if (group.ids.size() < MAX_IDS) {
            group.ids.add(report.id());
        }
    }

    /** Sendingen skjer i bakgrunnen, så en treg e-postserver aldri holder igjen brukeren. */
    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    void flush() {
        String text;
        int total;
        Map<String, Group> sending;
        synchronized (this) {
            if (waiting.isEmpty() || clock.instant().isBefore(nextMail)) {
                return;
            }
            sending = waiting;
            waiting = new LinkedHashMap<>();
            nextMail = clock.instant().plus(INTERVAL);
            total = sending.values().stream().mapToInt(g -> g.count).sum();
            text = text(sending);
        }
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject("Regnskap: " + (total == 1 ? "1 feil" : total + " feil"));
        message.setText(text);
        try {
            sender.send(message);
        } catch (MailException e) {
            log.warn("Kunne ikke sende feilvarsel på e-post ({}). Prøver igjen.", e.getClass().getSimpleName());
            putBack(sending);
        }
    }

    private synchronized void putBack(Map<String, Group> failed) {
        failed.forEach((key, old) -> waiting.merge(key, old, (a, b) -> {
            a.count += b.count;
            a.last = a.last.isAfter(b.last) ? a.last : b.last;
            return a;
        }));
    }

    private static String text(Map<String, Group> groups) {
        StringBuilder sb = new StringBuilder("Det har oppstått feil i appen.\n");
        groups.forEach((key, g) -> sb.append("\n").append(key).append("\n  Antall: ").append(g.count)
            .append("\n  Sist: ").append(TIME.format(g.last))
            .append("\n  Feilkode: ").append(String.join(", ", g.ids)).append("\n"));
        return sb.append("\nSøk etter feilkoden (error_id) i apploggen. Like feil samles, og det sendes høyst én e-post hvert kvarter.\n")
            .toString();
    }
}
