package no.aeregnskap.purchases;

import org.springframework.stereotype.Component;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** Avlesingen slik den lagres på bilaget */
@Component
class StoredReadings {

    private final JsonMapper json;

    StoredReadings(JsonMapper json) {
        this.json = json;
    }

    String write(VoucherSuggestion suggestion) {
        return json.writeValueAsString(suggestion);
    }

    /** {@code null} når bilaget ikke er lest, eller ble lest av en eldre versjon. Da leses det på nytt når det åpnes. */
    VoucherSuggestion read(String stored) {
        if (stored == null) {
            return null;
        }
        try {
            return json.readValue(stored, VoucherSuggestion.class);
        } catch (JacksonException e) {
            return null;
        }
    }
}
