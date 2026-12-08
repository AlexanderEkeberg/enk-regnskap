package no.aeregnskap.platform.observability;

import java.time.Clock;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ErrorEvents {

    private static final Logger log = LoggerFactory.getLogger(ErrorEvents.class);
    private final Clock clock;
    private final ErrorReporter reporter;

    ErrorEvents(Clock clock, ErrorReporter reporter) {
        this.clock = clock;
        this.reporter = reporter;
    }

    public enum Source { WEB, OUTBOX, EMAIL }

    /** Verdier fra forespørselen, feilmelding og stacktrace sendes aldri til logg eller rapport. */
    public String record(Source source, Throwable failure) {
        String id = UUID.randomUUID().toString();
        var event = new ErrorReport(id, clock.instant(), source.name(), failure.getClass().getSimpleName());
        log.atError().addKeyValue("error_id", id).addKeyValue("component", event.component())
            .addKeyValue("error_type", event.type()).log("Uventet feil");
        try {
            reporter.report(event);
        } catch (RuntimeException e) {
            log.atWarn().addKeyValue("error_id", id).log("Kunne ikke levere feilrapporten");
        }
        return id;
    }
}
