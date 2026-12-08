package no.aeregnskap.identity.internal;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import no.aeregnskap.identity.RateLimitStatistics;

/**
 * Begrenser antall forsøk per IP-adresse på innlogging, registrering og gjenoppretting (Bucket4j).
 * Kjører før Spring Security. IP-adressen kommer fra Caddy (X-Forwarded-For), som overskriver det
 * klienten sender.
 */
class RateLimitFilter extends OncePerRequestFilter {

    private final int authPerMinute;
    private final int registrationsPerHour;
    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
        .expireAfterAccess(Duration.ofHours(2))
        .maximumSize(100_000)
        .build();

    private final RateLimitStatistics statistics;

    RateLimitFilter(int authPerMinute, int registrationsPerHour, RateLimitStatistics statistics) {
        this.statistics = statistics;
        this.authPerMinute = authPerMinute;
        this.registrationsPerHour = registrationsPerHour;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!"POST".equals(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        Bucket bucket = null;
        if (path.equals("/api/v1/auth/register")) {
            bucket = buckets.get("register:" + network(request.getRemoteAddr()), k -> Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(registrationsPerHour)
                    .refillGreedy(registrationsPerHour, Duration.ofHours(1)).build())
                .build());
        } else if (path.equals("/api/v1/auth/recovery/request")) {
            bucket = buckets.get("recovery:" + network(request.getRemoteAddr()), k -> Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(registrationsPerHour)
                    .refillGreedy(registrationsPerHour, Duration.ofHours(1)).build())
                .build());
        } else if (path.startsWith("/api/v1/auth/") || path.equals("/login/webauthn")
                || path.equals("/webauthn/authenticate/options") || path.equals("/api/v1/security/step-up")
                || path.equals("/api/v1/security/password")) {
            bucket = buckets.get("auth:" + network(request.getRemoteAddr()), k -> Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(authPerMinute)
                    .refillGreedy(authPerMinute, Duration.ofMinutes(1)).build())
                .build());
        }
        if (bucket != null) {
            ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
            if (!probe.isConsumed()) {
                long seconds = Math.max(1, TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()));
                statistics.record(request.getRemoteAddr());
                response.setHeader("Retry-After", String.valueOf(seconds));
                ApiExceptionHandler.write(response, 429, "RATE_LIMITED", "For mange forsøk. Vent litt og prøv igjen.");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    /** Én IPv6-kunde har normalt et helt /64-nett. Grensen gjelder nettet, så den ikke omgås ved å bytte adresse. */
    static String network(String address) {
        if (address == null || address.indexOf(':') < 0) {
            return String.valueOf(address);
        }
        try {
            byte[] bytes = java.net.InetAddress.getByName(address).getAddress(); // har «:», så dette blir aldri et DNS-oppslag
            return bytes.length == 16 ? java.util.HexFormat.of().formatHex(bytes, 0, 8) : address;
        } catch (java.net.UnknownHostException e) {
            return address;
        }
    }
}
