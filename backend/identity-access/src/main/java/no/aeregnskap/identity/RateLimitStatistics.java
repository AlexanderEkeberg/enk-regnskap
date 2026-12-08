package no.aeregnskap.identity;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;

import org.springframework.stereotype.Component;

/**
 * Teller forespørsler som er stoppet av fartsgrensen siste døgn, til driftssiden.
 * Bare i minnet: tallet starter på null når appen startes på nytt. IP-adresser lagres ikke,
 * bare en kort hash for å telle hvor mange ulike adresser det gjelder.
 */
@Component
public class RateLimitStatistics {

    private static final Duration WINDOW = Duration.ofHours(24);
    private static final int MAX_ENTRIES = 10_000;

    public record Snapshot(int blocked, int addresses) {
    }

    private record Entry(Instant at, int addressHash) {
    }

    private final Clock clock;
    private final Deque<Entry> entries = new ArrayDeque<>();

    RateLimitStatistics(Clock clock) {
        this.clock = clock;
    }

    public synchronized void record(String address) {
        prune();
        if (entries.size() >= MAX_ENTRIES) {
            entries.removeFirst();
        }
        entries.addLast(new Entry(clock.instant(), address == null ? 0 : address.hashCode()));
    }

    public synchronized Snapshot last24Hours() {
        prune();
        var addresses = new HashSet<Integer>();
        entries.forEach(e -> addresses.add(e.addressHash()));
        return new Snapshot(entries.size(), addresses.size());
    }

    private void prune() {
        Instant oldest = clock.instant().minus(WINDOW);
        while (!entries.isEmpty() && entries.peekFirst().at().isBefore(oldest)) {
            entries.removeFirst();
        }
    }
}
