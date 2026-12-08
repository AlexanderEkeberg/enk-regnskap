package no.aeregnskap.platform.observability;

import java.time.Instant;

record ErrorReport(String id, Instant occurredAt, String component, String type) {
}
