package no.aeregnskap.platform;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Oversikt over de planlagte jobbene, til driftssiden: når de gikk sist, hvordan det gikk, og
 * «Kjør nå». En jobb kjører aldri to ganger samtidig; et nytt kall mens den går, hoppes over.
 */
@Component
public class ScheduledJobs {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobs.class);

    /** @param result kort tekst uten foretaksdata, f.eks. «3 sendt» */
    /** @param nextRun omtrent når jobben går neste gang ({@code null} før første kjøring) */
    public record Job(String key, String name, String schedule, Instant lastRun, String lastResult, boolean ok,
                      boolean running, Instant nextRun) {
    }

    private static final class Entry {
        final String name;
        final String schedule;
        final Duration interval;
        final Supplier<String> body;
        Instant lastRun;
        String lastResult;
        boolean ok = true;
        boolean running;

        Entry(String name, String schedule, Duration interval, Supplier<String> body) {
            this.name = name;
            this.schedule = schedule;
            this.interval = interval;
            this.body = body;
        }
    }

    private final Clock clock;
    private final Map<String, Entry> jobs = new LinkedHashMap<>();

    ScheduledJobs(Clock clock) {
        this.clock = clock;
    }

    /** @param interval tiden mellom kjøringene, brukt til å vise «Neste» */
    public synchronized void register(String key, String name, String schedule, Duration interval, Supplier<String> body) {
        jobs.put(key, new Entry(name, schedule, interval, body));
    }

    /** Kjører jobben nå i denne tråden. Returnerer {@code false} hvis den allerede kjører. */
    public boolean run(String key) {
        Entry entry;
        synchronized (this) {
            entry = jobs.get(key);
            if (entry == null) {
                throw new IllegalArgumentException("Ukjent jobb");
            }
            if (entry.running) {
                return false;
            }
            entry.running = true;
        }
        Instant started = clock.instant();
        String result;
        boolean ok;
        try {
            result = entry.body.get();
            ok = true;
        } catch (RuntimeException e) {
            // Jobben selv rapporterer feilen med referanse; her bare type, aldri innhold
            log.warn("Jobb feilet: jobb={} feiltype={}", key, e.getClass().getSimpleName());
            result = "Feilet";
            ok = false;
        }
        synchronized (this) {
            entry.lastRun = started;
            entry.lastResult = result;
            entry.ok = ok;
            entry.running = false;
        }
        return true;
    }

    /** «Kjør nå» fra drift: starter jobben i bakgrunnen. Returnerer {@code false} for ukjent jobb. */
    public synchronized boolean start(String key) {
        if (!jobs.containsKey(key)) {
            return false;
        }
        Thread.ofVirtual().name("jobb-" + key).start(() -> run(key));
        return true;
    }

    public synchronized List<Job> list() {
        var list = new ArrayList<Job>();
        jobs.forEach((key, e) -> list.add(new Job(key, e.name, e.schedule, e.lastRun, e.lastResult, e.ok, e.running,
            e.lastRun == null ? null : e.lastRun.plus(e.interval))));
        return list;
    }
}
