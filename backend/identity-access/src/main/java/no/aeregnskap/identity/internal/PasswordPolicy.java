package no.aeregnskap.identity.internal;

import org.springframework.stereotype.Component;

/** Kravene til passord, like ved registrering og ved bytte. */
@Component
class PasswordPolicy {

    static final int MIN_PASSWORD = 12;
    static final int MAX_PASSWORD = 128;

    private final BreachedPasswords breached;

    PasswordPolicy(BreachedPasswords breached) {
        this.breached = breached;
    }

    void check(String password) {
        if (password == null || password.codePointCount(0, password.length()) < MIN_PASSWORD) {
            throw ApiException.badRequest("PASSWORD_TOO_SHORT", "Passordet må ha minst " + MIN_PASSWORD + " tegn.");
        }
        if (password.length() > MAX_PASSWORD) {
            throw ApiException.badRequest("PASSWORD_TOO_LONG", "Passordet kan ha maks " + MAX_PASSWORD + " tegn.");
        }
        if (breached.isBreached(password)) {
            throw ApiException.badRequest("PASSWORD_BREACHED",
                "Dette passordet finnes i kjente datalekkasjer. Velg et annet.");
        }
    }
}
