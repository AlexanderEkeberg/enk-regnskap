package no.aeregnskap.platform.health;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Enkel sjekk som frontend og Caddy kan bruke for å se at API-et svarer.
 * Den detaljerte helsesjekken (database, disk, backup) ligger i Actuator på en
 * egen intern port, med eget token for overvåkingsforespørsler via Caddy.
 */
@RestController
class HealthController {

    @GetMapping("/api/health")
    Map<String, String> health() {
        return Map.of("status", "ok");
    }
}
