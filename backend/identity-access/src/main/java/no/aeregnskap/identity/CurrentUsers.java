package no.aeregnskap.identity;

import java.util.Optional;

import org.springframework.security.core.context.SecurityContextHolder;

import no.aeregnskap.identity.internal.AppAuthentication;
import no.aeregnskap.identity.internal.AuthStage;

/** Gir innlogget bruker for gjeldende forespørsel, bare når innloggingen er fullført (begge faktorer). */
public final class CurrentUsers {

    private CurrentUsers() {
    }

    public static Optional<CurrentUser> current() {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof AppAuthentication auth
                && auth.stage() == AuthStage.FULL) {
            return Optional.of(auth.user());
        }
        return Optional.empty();
    }
}
