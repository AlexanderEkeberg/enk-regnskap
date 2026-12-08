package no.aeregnskap.identity.internal;

import java.io.IOException;
import java.time.Instant;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.http.HttpMethod;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;

/**
 * Håndhever tidsgrensene for økten på hver forespørsel:
 * mellomtrinn som er gått ut, maks levetid (24 t) og lås etter inaktivitet (1 t).
 */
class SessionPolicyFilter extends OncePerRequestFilter {

    /** Tillatt mens økten er låst: lese status, låse opp, logge ut. */
    private static final Set<String> ALLOWED_WHEN_LOCKED = Set.of(
        "/api/v1/auth/status", "/api/v1/auth/csrf", "/api/v1/auth/unlock", "/api/v1/auth/logout",
        "/webauthn/authenticate/options", "/login/webauthn");

    /** Teller ikke som aktivitet (frontend spør jevnlig om status). */
    private static final Set<String> PASSIVE = Set.of("/api/v1/auth/status", "/api/v1/auth/csrf");

    private final AuthSessions sessions;
    private final AuditLog audit;

    SessionPolicyFilter(AuthSessions sessions, AuditLog audit) {
        this.sessions = sessions;
        this.audit = audit;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        AppAuthentication auth = AuthSessions.current();
        HttpSession session = request.getSession(false);
        if (auth == null || session == null) {
            chain.doFilter(request, response);
            return;
        }
        Instant now = sessions.now();
        String path = request.getRequestURI();

        if (auth.stage() != AuthStage.FULL) {
            if (session.getAttribute(AuthSessions.ATTR_STAGE_EXPIRES_AT) instanceof Instant exp && exp.isBefore(now)) {
                sessions.clear(request);
            }
            chain.doFilter(request, response);
            return;
        }

        Instant loginAt = (Instant) session.getAttribute(AuthSessions.ATTR_LOGIN_AT);
        if (loginAt == null || loginAt.plus(AuthSessions.MAX_LIFETIME).isBefore(now)) {
            audit.recordNow(AuditEvent.of("SESSION_EXPIRED").actor(auth.user().id()).ip(AuthSessions.ip(request)));
            sessions.clear(request);
            ApiExceptionHandler.write(response, 401, "SESSION_EXPIRED", "Økten er utløpt. Logg inn på nytt.");
            return;
        }

        Instant lastActivity = (Instant) session.getAttribute(AuthSessions.ATTR_LAST_ACTIVITY);
        boolean locked = Boolean.TRUE.equals(session.getAttribute(AuthSessions.ATTR_LOCKED))
            || lastActivity == null || lastActivity.plus(AuthSessions.IDLE_LOCK).isBefore(now);
        if (locked) {
            if (!Boolean.TRUE.equals(session.getAttribute(AuthSessions.ATTR_LOCKED))) {
                session.setAttribute(AuthSessions.ATTR_LOCKED, Boolean.TRUE);
                audit.recordNow(AuditEvent.of("SESSION_LOCKED").actor(auth.user().id()).ip(AuthSessions.ip(request)));
            }
            if (!ALLOWED_WHEN_LOCKED.contains(path)) {
                ApiExceptionHandler.write(response, 401, "SESSION_LOCKED", "Skjermen er låst. Lås opp for å fortsette.");
                return;
            }
        } else if (!passive(request, path)) {
            session.setAttribute(AuthSessions.ATTR_LAST_ACTIVITY, now);
        }
        chain.doFilter(request, response);
    }

    private boolean passive(HttpServletRequest request, String path) {
        return PASSIVE.contains(path)
            || (HttpMethod.GET.matches(request.getMethod()) && "/api/v1/company/onboarding".equals(path));
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return true;
    }

    static void clearContext() {
        SecurityContextHolder.clearContext();
    }
}
