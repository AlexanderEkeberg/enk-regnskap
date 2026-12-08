package no.aeregnskap.identity.internal;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;

/**
 * Etter vellykket passkey: bytter Spring Securitys {@code WebAuthnAuthentication} ut med vår egen
 * innlogging. Er økten allerede innlogget for samme bruker, er det opplåsing eller step-up.
 */
@Component
class WebAuthnHandlers implements AuthenticationSuccessHandler, AuthenticationFailureHandler {

    private final UserAccounts accounts;
    private final AuthSessions sessions;
    private final AuditLog audit;

    WebAuthnHandlers(UserAccounts accounts, AuthSessions sessions, AuditLog audit) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.audit = audit;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException {
        UUID userId;
        try {
            userId = UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException e) {
            reject(request, response, null);
            return;
        }
        // Den midlertidige låsen gjelder gjetting av passord og koder. En passkey kan ikke gjettes, så eieren
        // kommer inn selv om noen andre har tastet feil passord. Kontoer stengt av drift stoppes av active().
        var user = accounts.findById(userId).filter(u -> u.active() && u.emailVerified());
        if (user.isEmpty()) {
            reject(request, response, userId);
            return;
        }
        if (sessions.isActiveFullSessionFor(request, userId)) {
            sessions.reauthenticated(request, response, user.get(), "PASSKEY");
        } else {
            sessions.completeLogin(request, response, user.get(), "PASSKEY");
        }
        response.setContentType("application/json");
        response.getWriter().write("{\"authenticated\":true,\"next\":\"DONE\"}");
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
                                        AuthenticationException exception) throws IOException {
        audit.recordNow(AuditEvent.of("LOGIN_FAILED").ip(AuthSessions.ip(request)).detail("factor", "passkey"));
        ApiExceptionHandler.write(response, 401, "PASSKEY_FAILED", "Innlogging med passkey mislyktes. Prøv igjen.");
    }

    private void reject(HttpServletRequest request, HttpServletResponse response, UUID userId) throws IOException {
        audit.recordNow(AuditEvent.of("LOGIN_FAILED").actor(userId).ip(AuthSessions.ip(request))
            .detail("factor", "passkey").detail("reason", "account_not_usable"));
        sessions.clear(request);
        ApiExceptionHandler.write(response, 401, "PASSKEY_FAILED", "Innlogging med passkey mislyktes.");
    }
}
