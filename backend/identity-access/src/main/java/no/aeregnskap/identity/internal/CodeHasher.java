package no.aeregnskap.identity.internal;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Hasher korte koder (gjenopprettingskoder og e-postkoder) med HMAC og en nøkkel som ikke står i databasen.
 * En kopi av databasen er dermed ikke nok til å prøve seg fram til kodene.
 * Nøkkelen avledes av {@code TOTP_ENCRYPTION_KEY}. Byttes den, må brukerne lage nye gjenopprettingskoder.
 */
@Component
class CodeHasher {

    static final String PREFIX = "v2:";

    private final SecretKeySpec key;

    CodeHasher(@Value("${regnskap.security.totp-encryption-key:}") String base64Key) {
        this.key = new SecretKeySpec(
            hmac(new SecretKeySpec(TotpCipher.keyBytes(base64Key), "HmacSHA256"), "regnskap:engangskoder:v2"), "HmacSHA256");
    }

    String hash(String value) {
        return PREFIX + HexFormat.of().formatHex(hmac(key, value));
    }

    private static byte[] hmac(SecretKeySpec key, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
