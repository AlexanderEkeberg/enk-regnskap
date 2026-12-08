package no.aeregnskap.identity.internal;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.stereotype.Component;

/**
 * Kobling mellom våre brukere og Spring Securitys passkey-tabeller. {@code user_entities.name} er
 * brukerens id (endres aldri); {@code display_name} er e-posten, som vises i passordbehandleren.
 */
@Component
class Passkeys {

    /** @param id avledet id; selve nøkkel-id-en sendes ikke ut */
    record Passkey(String id, String label, Instant created, Instant lastUsed) {
    }

    private final JdbcClient jdbc;
    private final PublicKeyCredentialUserEntityRepository userEntities;
    private final UserCredentialRepository credentials;

    Passkeys(JdbcClient jdbc, PublicKeyCredentialUserEntityRepository userEntities, UserCredentialRepository credentials) {
        this.credentials = credentials;
        this.jdbc = jdbc;
        this.userEntities = userEntities;
    }

    void ensureUserEntity(UUID userId, String email) {
        if (userEntities.findByUsername(userId.toString()) == null) {
            userEntities.save(ImmutablePublicKeyCredentialUserEntity.builder()
                .id(Bytes.random())
                .name(userId.toString())
                .displayName(email)
                .build());
        }
    }

    int count(UUID userId) {
        return jdbc.sql("""
                SELECT count(*) FROM user_credentials c
                JOIN user_entities e ON e.id = c.user_entity_user_id
                WHERE e.name = ?""")
            .param(userId.toString()).query(Long.class).single().intValue();
    }

    /** Brukerens egne passkeys, nyeste først. */
    List<Passkey> list(UUID userId) {
        return records(userId).stream()
            .map(r -> new Passkey(publicId(r), r.getLabel(), r.getCreated(), r.getLastUsed()))
            .sorted(Comparator.comparing(Passkey::created, Comparator.nullsLast(Comparator.reverseOrder())))
            .toList();
    }

    /** Fjerner en av brukerens egne passkeys. Returnerer navnet, eller tomt hvis brukeren ikke har den. */
    Optional<String> remove(UUID userId, String id) {
        var found = records(userId).stream().filter(r -> publicId(r).equals(id)).findFirst();
        found.ifPresent(r -> credentials.delete(r.getCredentialId()));
        return found.map(CredentialRecord::getLabel);
    }

    private List<CredentialRecord> records(UUID userId) {
        var entity = userEntities.findByUsername(userId.toString());
        return entity == null ? List.of() : credentials.findByUserId(entity.getId());
    }

    private static String publicId(CredentialRecord record) {
        return Crypto.sha256Hex("passkey:" + record.getCredentialId().toBase64UrlString()).substring(0, 32);
    }
}
