package no.aeregnskap.platform.observability;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;

/** Bare lokalt: de 100 nyeste rapportene i minnet. */
class DemoErrorReporter implements ErrorReporter {

    private static final int MAX_REPORTS = 100;
    private final Deque<ErrorReport> reports = new ArrayDeque<>();

    @Override
    public synchronized void report(ErrorReport report) {
        if (reports.size() == MAX_REPORTS) {
            reports.removeFirst();
        }
        reports.addLast(report);
    }

    synchronized Optional<ErrorReport> find(String id) {
        return reports.stream().filter(report -> report.id().equals(id)).findFirst();
    }
}
