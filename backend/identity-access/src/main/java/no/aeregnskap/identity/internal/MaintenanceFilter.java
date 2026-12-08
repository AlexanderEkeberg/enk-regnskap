package no.aeregnskap.identity.internal;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.web.filter.OncePerRequestFilter;

import no.aeregnskap.platform.SystemNotices;

/**
 * Vedlikeholdsmodus: vanlige brukere får 503 på alt utenom innlogging og status.
 * Driftskontoen kommer fortsatt inn, så den kan slå vedlikehold av igjen.
 */
class MaintenanceFilter extends OncePerRequestFilter {

    private final SystemNotices notices;

    MaintenanceFilter(SystemNotices notices) {
        this.notices = notices;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.startsWith("/api/v1/") && !path.startsWith("/api/v1/auth/") && !isOperator()
                && notices.current().maintenance()) {
            ApiExceptionHandler.write(response, 503, "MAINTENANCE",
                "Vi oppdaterer systemet. Ingen data går tapt. Prøv igjen om litt.");
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean isOperator() {
        AppAuthentication auth = AuthSessions.current();
        return auth != null && auth.stage() == AuthStage.FULL && "OPERATOR".equals(auth.user().role());
    }
}
