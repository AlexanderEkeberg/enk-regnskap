package no.aeregnskap.identity.internal;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;
import no.aeregnskap.identity.CurrentUser;
import no.aeregnskap.platform.mail.Mailer;

/**
 * Alt som har med økten å gjøre: trinn i innloggingen, tidsgrenser, lås og step-up.
 *
 * <ul>
 *   <li>Maks levetid 24 timer fra innlogging.</li>
 *   <li>Låses etter 1 time uten aktivitet; låses opp med passkey eller passord.</li>
 *   <li>Mellomtrinn (venter på andre faktor) varer 5 minutter, oppsett 30 minutter.</li>
 *   <li>Step-up (ny bekreftelse før sensitive handlinger) gjelder i 5 minutter.</li>
 * </ul>
 */
@Component
class AuthSessions {

    static final Duration MAX_LIFETIME = Duration.ofHours(24);
    static final Duration IDLE_LOCK = Duration.ofHours(1);
    static final Duration SECOND_FACTOR_TIMEOUT = Duration.ofMinutes(5);
    static final Duration SETUP_TIMEOUT = Duration.ofMinutes(30);
    static final Duration STEP_UP_VALIDITY = Duration.ofMinutes(5);

    static final String ATTR_LOGIN_METHOD = "regnskap.loginMethod";
    static final String ATTR_LOGIN_AT = "regnskap.loginAt";
    static final String ATTR_LAST_ACTIVITY = "regnskap.lastActivity";
    static final String ATTR_LOCKED = "regnskap.locked";
    static final String ATTR_STEP_UP_AT = "regnskap.stepUpAt";
    static final String ATTR_STAGE_EXPIRES_AT = "regnskap.stageExpiresAt";
    static final String ATTR_PENDING_VERIFICATION = "regnskap.pendingVerification";
    static final String ATTR_USER_AGENT = "regnskap.userAgent";
    static final String ATTR_IP = "regnskap.ip";

    static final String DEVICE_COOKIE = "regnskap_device";

    private final SecurityContextRepository contextRepository;
    private final Clock clock;
    private final UserAccounts accounts;
    private final KnownDevices devices;
    private final AuditLog audit;
    private final Mailer mailer;

    AuthSessions(SecurityContextRepository contextRepository, Clock clock, UserAccounts accounts,
                 KnownDevices devices, AuditLog audit, Mailer mailer) {
        this.contextRepository = contextRepository;
        this.clock = clock;
        this.accounts = accounts;
        this.devices = devices;
        this.audit = audit;
        this.mailer = mailer;
    }

    Instant now() {
        return clock.instant();
    }

    static String ip(HttpServletRequest request) {
        return request.getRemoteAddr();
    }

    /** Gjeldende innlogging i økten, uansett trinn. */
    static AppAuthentication current() {
        return SecurityContextHolder.getContext().getAuthentication() instanceof AppAuthentication a ? a : null;
    }

    /** Setter et mellomtrinn (andre faktor eller oppsett). Ny økt-id for å hindre session fixation. */
    void setStage(HttpServletRequest request, HttpServletResponse response, CurrentUser user, AuthStage stage) {
        Duration timeout = stage == AuthStage.SECOND_FACTOR ? SECOND_FACTOR_TIMEOUT : SETUP_TIMEOUT;
        save(request, response, new AppAuthentication(user, stage));
        HttpSession session = request.getSession();
        session.setAttribute(ATTR_STAGE_EXPIRES_AT, now().plus(timeout));
        session.removeAttribute(ATTR_PENDING_VERIFICATION);
    }

    /** Fullfører innloggingen: full tilgang, nye tidsgrenser, enhetssjekk og revisjonsspor. */
    void completeLogin(HttpServletRequest request, HttpServletResponse response, UserAccount user, String method) {
        Instant now = now();
        save(request, response, new AppAuthentication(user.toCurrentUser(), AuthStage.FULL));
        HttpSession session = request.getSession();
        session.removeAttribute(ATTR_STAGE_EXPIRES_AT);
        session.removeAttribute(ATTR_PENDING_VERIFICATION);
        session.setAttribute(ATTR_LOGIN_METHOD, method);
        session.setAttribute(ATTR_LOGIN_AT, now);
        session.setAttribute(ATTR_LAST_ACTIVITY, now);
        session.setAttribute(ATTR_STEP_UP_AT, now);
        session.setAttribute(ATTR_LOCKED, Boolean.FALSE);
        session.setAttribute(ATTR_USER_AGENT, truncate(request.getHeader("User-Agent")));
        session.setAttribute(ATTR_IP, ip(request));
        accounts.resetFailures(user.id());
        checkDevice(request, response, user, now);
        audit.recordNow(AuditEvent.of("LOGIN_SUCCEEDED").actor(user.id()).ip(ip(request)).detail("method", method));
    }

    /** Låser opp eller gir step-up i en økt som allerede er fullt innlogget for samme bruker. */
    void reauthenticated(HttpServletRequest request, HttpServletResponse response, UserAccount user, String method) {
        Instant now = now();
        save(request, response, new AppAuthentication(user.toCurrentUser(), AuthStage.FULL));
        HttpSession session = request.getSession();
        session.setAttribute(ATTR_LOGIN_METHOD, method);
        boolean wasLocked = Boolean.TRUE.equals(session.getAttribute(ATTR_LOCKED));
        session.setAttribute(ATTR_LOCKED, Boolean.FALSE);
        session.setAttribute(ATTR_LAST_ACTIVITY, now);
        session.setAttribute(ATTR_STEP_UP_AT, now);
        accounts.resetFailures(user.id());
        audit.recordNow(AuditEvent.of(wasLocked ? "SESSION_UNLOCKED" : "STEP_UP_SUCCEEDED")
            .actor(user.id()).ip(ip(request)).detail("method", method));
    }

    /** True hvis økten er fullt innlogget for denne brukeren og ikke utløpt (kan låses opp / step-up). */
    boolean isActiveFullSessionFor(HttpServletRequest request, UUID userId) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return false;
        }
        Object loginAt = session.getAttribute(ATTR_LOGIN_AT);
        Object owner = session.getAttribute("regnskap.userId");
        return loginAt instanceof Instant at && !at.plus(MAX_LIFETIME).isBefore(now()) && userId.equals(owner);
    }

    boolean hasRecentStepUp(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session != null && session.getAttribute(ATTR_STEP_UP_AT) instanceof Instant at
            && at.plus(STEP_UP_VALIDITY).isAfter(now());
    }

    void requireStepUp(HttpServletRequest request) {
        if (!hasRecentStepUp(request)) {
            throw ApiException.forbidden("STEP_UP_REQUIRED", "Bekreft at det er deg før du gjør denne endringen.");
        }
    }

    void clear(HttpServletRequest request) {
        SecurityContextHolder.clearContext();
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
    }

    private void save(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        if (request.getSession(false) != null) {
            request.changeSessionId();
        }
        HttpSession session = request.getSession(true);
        if (authentication instanceof AppAuthentication app) {
            session.setAttribute("regnskap.userId", app.user().id());
        }
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
    }

    private void checkDevice(HttpServletRequest request, HttpServletResponse response, UserAccount user, Instant now) {
        String token = null;
        if (request.getCookies() != null) {
            for (Cookie c : request.getCookies()) {
                if (DEVICE_COOKIE.equals(c.getName()) && c.getValue().matches("[A-Za-z0-9_-]{20,100}")) {
                    token = c.getValue();
                }
            }
        }
        if (token == null) {
            token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(Crypto.randomBytes(32));
            Cookie cookie = new Cookie(DEVICE_COOKIE, token);
            cookie.setHttpOnly(true);
            cookie.setSecure(true);
            cookie.setPath("/");
            cookie.setMaxAge((int) Duration.ofDays(400).toSeconds());
            cookie.setAttribute("SameSite", "Strict");
            response.addCookie(cookie);
        }
        String userAgent = request.getHeader("User-Agent");
        if (devices.register(user.id(), token, userAgent, now) == KnownDevices.Result.NEW) {
            audit.recordNow(AuditEvent.of("NEW_DEVICE_LOGIN").actor(user.id()).ip(ip(request)));
            mailer.send(user.email(), "Ny innlogging i AE Regnskap", """
                Hei %s,

                Det ble logget inn på kontoen din fra en ny enhet:
                %s
                IP-adresse: %s

                Var det deg, trenger du ikke gjøre noe.
                Var det ikke deg: logg inn, gå til Innstillinger → Konto og sikkerhet, velg «Logg ut alle andre»
                og bytt passord.
                """.formatted(user.fullName(), userAgent == null ? "ukjent nettleser" : truncate(userAgent), ip(request)));
        }
    }

    private static String truncate(String s) {
        return s == null ? null : s.length() <= 300 ? s : s.substring(0, 300);
    }
}
