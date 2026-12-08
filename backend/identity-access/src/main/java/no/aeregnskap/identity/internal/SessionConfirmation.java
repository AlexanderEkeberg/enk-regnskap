package no.aeregnskap.identity.internal;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import no.aeregnskap.identity.IdentityConfirmation;
import no.aeregnskap.platform.web.ApiProblem;

@Component
class SessionConfirmation implements IdentityConfirmation {

    private final AuthSessions sessions;
    /** Spring gir alltid gjeldende forespørsel */
    private final HttpServletRequest request;

    SessionConfirmation(AuthSessions sessions, HttpServletRequest request) {
        this.sessions = sessions;
        this.request = request;
    }

    @Override
    public void require() {
        if (!sessions.hasRecentStepUp(request)) {
            throw new ApiProblem(HttpStatus.FORBIDDEN, "STEP_UP_REQUIRED", "Bekreft at det er deg før du fortsetter.");
        }
    }
}
