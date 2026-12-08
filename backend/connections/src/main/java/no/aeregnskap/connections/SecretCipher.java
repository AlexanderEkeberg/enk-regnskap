package no.aeregnskap.connections;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;

import no.aeregnskap.platform.DemoValue;

/**
 * Krypterer passord og API-nøkler for tilkoblinger med AES-256-GCM. Nøkkelen kommer fra
 * {@code CONNECTIONS_ENCRYPTION_KEY} (base64, 32 byte) og står aldri i databasen.
 * Foretakets id brukes som tilleggsdata, så en kryptert verdi ikke kan flyttes til et annet foretak.
 */
@Component
class SecretCipher {

    /** Bare for lokal utvikling. Appen nekter å starte i produksjon med denne. */
    static final String DEMO_KEY = "ZGVtby10aWxrb2JsaW5nZXIta3VuLWxva2FsdC0hISE=";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKey key;

    SecretCipher(@Value("${regnskap.connections.encryption-key:}") String base64Key) {
        byte[] raw = Base64.getDecoder().decode(isDemo(base64Key) ? DEMO_KEY : base64Key.trim());
        if (raw.length != 32) {
            throw new IllegalStateException("CONNECTIONS_ENCRYPTION_KEY må være 32 byte (base64). Lag en med: openssl rand -base64 32");
        }
        this.key = new SecretKeySpec(raw, "AES");
    }

    static boolean isDemo(String base64Key) {
        return base64Key == null || base64Key.isBlank() || DEMO_KEY.equals(base64Key.trim());
    }

    byte[] encrypt(String plain, java.util.UUID companyId) {
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            cipher.updateAAD(companyId.toString().getBytes(StandardCharsets.US_ASCII));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    String decrypt(byte[] stored, java.util.UUID companyId) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, stored, 0, 12));
            cipher.updateAAD(companyId.toString().getBytes(StandardCharsets.US_ASCII));
            return new String(cipher.doFinal(stored, 12, stored.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Kunne ikke dekryptere tilkoblingen", e);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Demo {
        @Bean
        DemoValue connectionsKeyDemoValue(@Value("${regnskap.connections.encryption-key:}") String key) {
            return new DemoValue("CONNECTIONS_ENCRYPTION_KEY", isDemo(key),
                "Lag ekte nøkkel med «openssl rand -base64 32» og sett CONNECTIONS_ENCRYPTION_KEY på serveren.");
        }
    }
}
