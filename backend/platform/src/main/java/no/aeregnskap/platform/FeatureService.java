package no.aeregnskap.platform;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class FeatureService {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final String ownerOrgNumber;
    private Map<String, String> states = Map.of();
    private Instant expiresAt = Instant.MIN;

    FeatureService(JdbcClient jdbc, Clock clock, @Value("${regnskap.operations.owner-org-number:}") String ownerOrgNumber) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.ownerOrgNumber = ownerOrgNumber.strip();
    }

    /** Brukes i en godkjent foretakstransaksjon. RLS avgjør hvilke utvalg som er tilgjengelige. */
    public boolean enabled(String key) {
        String state = state(key);
        if ("OFF".equals(state)) {
            return false;
        }
        var orgNumber = jdbc.sql("SELECT org_number FROM companies WHERE id = current_company_id()")
            .query(String.class).optional();
        return orgNumber.isPresent() && switch (state) {
            case "ALL" -> true;
            case "ONLY_ME" -> orgNumber.get().equals(ownerOrgNumber);
            case "SELECTED" -> jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM feature_flag_companies
                    WHERE flag_key = ? AND company_id = current_company_id())
                """).param(key).query(Boolean.class).single();
            default -> false;
        };
    }

    /** For funksjoner uten et foretak å spørre om, f.eks. før innlogging. Bare «Alle» slår dem på. */
    public boolean enabledForAll(String key) {
        return "ALL".equals(state(key));
    }

    public synchronized void invalidate() {
        expiresAt = Instant.MIN;
    }

    private synchronized String state(String key) {
        Instant now = clock.instant();
        if (!now.isBefore(expiresAt)) {
            var rows = jdbc.sql("SELECT key, state FROM feature_flags").query().listOfRows();
            var snapshot = new java.util.HashMap<String, String>();
            rows.forEach(row -> snapshot.put((String) row.get("key"), (String) row.get("state")));
            states = Map.copyOf(snapshot);
            expiresAt = now.plusSeconds(5);
        }
        return states.getOrDefault(key, "OFF");
    }
}
