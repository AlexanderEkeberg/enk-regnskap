package no.aeregnskap.identity.internal;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Krypterer TOTP-hemmeligheter med AES-256-GCM før de lagres. Nøkkelen kommer fra
 * {@code TOTP_ENCRYPTION_KEY} (base64, 32 byte) og står aldri i databasen.
 * Lagret format: 12 byte IV + chiffertekst med autentiseringstagg.
 */
@Component
class TotpCipher {

    /** Bare for lokal utvikling. Appen nekter å starte i produksjon med denne. */
    static final String DEMO_KEY = "ZGVtby1ub2trZWwtYnl0dC1tZWctZm9yLXByb2QhISE=";

    static final int KEY_VERSION = 1;

    private final SecretKey key;

    TotpCipher(@Value("${regnskap.security.totp-encryption-key:}") String base64Key) {
        this.key = new SecretKeySpec(keyBytes(base64Key), "AES");
    }

    static byte[] keyBytes(String base64Key) {
        byte[] raw = Base64.getDecoder().decode(isDemo(base64Key) ? DEMO_KEY : base64Key.trim());
        if (raw.length != 32) {
            throw new IllegalStateException("TOTP_ENCRYPTION_KEY må være 32 byte (base64). Lag en med: openssl rand -base64 32");
        }
        return raw;
    }

    /** Tom verdi betyr demo-nøkkelen. */
    static boolean isDemo(String base64Key) {
        return base64Key == null || base64Key.isBlank() || DEMO_KEY.equals(base64Key.trim());
    }

    byte[] encrypt(byte[] plain) {
        try {
            byte[] iv = Crypto.randomBytes(12);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(plain);
            return ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    byte[] decrypt(byte[] stored) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, stored, 0, 12));
            return cipher.doFinal(stored, 12, stored.length - 12);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Kunne ikke dekryptere TOTP-hemmelighet", e);
        }
    }
}
