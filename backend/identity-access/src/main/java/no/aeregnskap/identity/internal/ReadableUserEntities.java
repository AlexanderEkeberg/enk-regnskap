package no.aeregnskap.identity.internal;

import java.util.UUID;

import org.springframework.security.web.webauthn.api.Bytes;
import org.springframework.security.web.webauthn.api.ImmutablePublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.api.PublicKeyCredentialUserEntity;
import org.springframework.security.web.webauthn.management.PublicKeyCredentialUserEntityRepository;

/**
 * Passkey-brukeren lagres med bruker-id-en som navn, fordi innloggingen slår opp brukeren på den.
 * Men navnet sendes også til nettleseren når en ny passkey lages, og vises i nøkkelringen
 * (Passord-appen på Mac/iPhone). Derfor bytter vi det ut med e-posten og hele navnet akkurat der.
 *
 * <p>Bare {@link #findByUsername} endres: den brukes når passkeyen lages. {@link #findById} brukes ved
 * innlogging og må fortsatt gi bruker-id-en som navn.
 */
final class ReadableUserEntities implements PublicKeyCredentialUserEntityRepository {

    private final PublicKeyCredentialUserEntityRepository delegate;
    private final UserAccounts accounts;

    ReadableUserEntities(PublicKeyCredentialUserEntityRepository delegate, UserAccounts accounts) {
        this.delegate = delegate;
        this.accounts = accounts;
    }

    @Override
    public PublicKeyCredentialUserEntity findByUsername(String username) {
        PublicKeyCredentialUserEntity stored = delegate.findByUsername(username);
        if (stored == null) {
            return null;
        }
        UUID userId;
        try {
            userId = UUID.fromString(username);
        } catch (IllegalArgumentException e) {
            return stored;
        }
        return accounts.findById(userId)
            .<PublicKeyCredentialUserEntity>map(user -> ImmutablePublicKeyCredentialUserEntity.builder()
                .id(stored.getId())
                .name(user.email())
                .displayName(user.fullName() == null || user.fullName().isBlank() ? user.email() : user.fullName())
                .build())
            .orElse(stored);
    }

    @Override
    public PublicKeyCredentialUserEntity findById(Bytes id) {
        return delegate.findById(id);
    }

    @Override
    public void save(PublicKeyCredentialUserEntity userEntity) {
        delegate.save(userEntity);
    }

    @Override
    public void delete(Bytes id) {
        delegate.delete(id);
    }
}
