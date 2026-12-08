package no.aeregnskap.identity.internal;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.CredentialRecord;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;
import org.springframework.security.web.webauthn.management.UserCredentialRepository;

import no.aeregnskap.audit.AuditEvent;
import no.aeregnskap.audit.AuditLog;

/** Skriver til revisjonssporet når en passkey legges til eller fjernes. */
class AuditingUserCredentialRepository implements UserCredentialRepository {

    /** Pakker inn lagringen av en ny passkey, så den kan skje sammen med andre endringer eller avvises. */
    interface Registration {
        void run(UUID userId, Runnable store);
    }

    private final UserCredentialRepository delegate;
    private final Consumer<UUID> onRegistered;
    private final Registration registration;
    private final PublicKeyCredentialUserEntityRepository userEntities;
    private final AuditLog audit;

    AuditingUserCredentialRepository(UserCredentialRepository delegate,
                                     PublicKeyCredentialUserEntityRepository userEntities, AuditLog audit,
                                     Registration registration, Consumer<UUID> onRegistered) {
        this.registration = registration;
        this.onRegistered = onRegistered;
        this.delegate = delegate;
        this.userEntities = userEntities;
        this.audit = audit;
    }

    @Override
    public void save(CredentialRecord record) {
        boolean isNew = delegate.findByCredentialId(record.getCredentialId()) == null;
        if (!isNew) {
            delegate.save(record);
            return;
        }
        UUID userId = userId(record.getUserEntityUserId());
        registration.run(userId, () -> {
            delegate.save(record);
            audit.record(AuditEvent.of("PASSKEY_REGISTERED").actor(userId).detail("label", record.getLabel()));
        });
        onRegistered.accept(userId);
    }

    @Override
    public void delete(Bytes credentialId) {
        CredentialRecord existing = delegate.findByCredentialId(credentialId);
        delegate.delete(credentialId);
        if (existing != null) {
            audit.record(AuditEvent.of("PASSKEY_REMOVED").actor(userId(existing.getUserEntityUserId())));
        }
    }

    @Override
    public CredentialRecord findByCredentialId(Bytes credentialId) {
        return delegate.findByCredentialId(credentialId);
    }

    @Override
    public List<CredentialRecord> findByUserId(Bytes userId) {
        return delegate.findByUserId(userId);
    }

    private UUID userId(Bytes userEntityId) {
        var entity = userEntities.findById(userEntityId);
        try {
            return entity == null ? null : UUID.fromString(entity.getName());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
