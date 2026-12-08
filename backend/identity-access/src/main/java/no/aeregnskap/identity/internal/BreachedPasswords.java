package no.aeregnskap.identity.internal;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Sjekker om et passord finnes i kjente datalekkasjer (Have I Been Pwned, k-anonymitet).
 * Bare de 5 første tegnene av SHA-1-hashen sendes ut; resten sammenlignes lokalt.
 * Svarer tjenesten ikke, godtas passordet (registrering skal ikke stoppe av den grunn).
 * Slås av med {@code regnskap.security.breached-password-check=off} (brukes i tester).
 */
@Component
class BreachedPasswords {

    private static final Logger log = LoggerFactory.getLogger(BreachedPasswords.class);

    private final boolean enabled;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();

    BreachedPasswords(@Value("${regnskap.security.breached-password-check:hibp}") String mode) {
        this.enabled = "hibp".equals(mode);
    }

    boolean isBreached(String password) {
        if (!enabled) {
            return false;
        }
        try {
            String sha1 = HexFormat.of().withUpperCase().formatHex(
                MessageDigest.getInstance("SHA-1").digest(password.getBytes(StandardCharsets.UTF_8)));
            String prefix = sha1.substring(0, 5);
            String suffix = sha1.substring(5);
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.pwnedpasswords.com/range/" + prefix))
                .timeout(Duration.ofSeconds(3))
                .header("Add-Padding", "true")
                .header("User-Agent", "regnskap-passordsjekk")
                .GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                log.warn("Passordsjekk svarte {}, hopper over", response.statusCode());
                return false;
            }
            return response.body().lines().anyMatch(line -> {
                int colon = line.indexOf(':');
                return colon > 0 && line.substring(0, colon).toUpperCase(Locale.ROOT).equals(suffix)
                    && !line.substring(colon + 1).trim().equals("0");
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            log.warn("Passordsjekk var utilgjengelig ({})", e.getClass().getSimpleName());
            return false;
        }
    }
}
