package no.aeregnskap.identity;

import java.io.Serializable;
import java.util.UUID;

/** Innlogget bruker. Andre moduler henter den med {@link CurrentUsers}. */
public record CurrentUser(UUID id, String email, String fullName, String role) implements Serializable {
}
