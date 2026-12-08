package no.aeregnskap.identity.internal;

import java.time.Instant;
import java.util.UUID;

import no.aeregnskap.identity.CurrentUser;

record UserAccount(UUID id, String email, String fullName, String passwordHash, Instant emailVerifiedAt,
                   String role, String status, int failedLoginCount, Instant lockedUntil) {

    boolean emailVerified() {
        return emailVerifiedAt != null;
    }

    boolean active() {
        return "ACTIVE".equals(status);
    }

    boolean lockedAt(Instant now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    CurrentUser toCurrentUser() {
        return new CurrentUser(id, email, fullName, role);
    }
}
