package no.aeregnskap.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import org.junit.jupiter.api.Test;

/** TOTP mot testvektorene i RFC 6238, og kryptering av hemmeligheten. */
class TotpTest {

    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void rfc6238Testvektorer() {
        assertThat(code(59)).isEqualTo("94287082");
        assertThat(code(1111111109)).isEqualTo("07081804");
        assertThat(code(1111111111)).isEqualTo("14050471");
        assertThat(code(1234567890)).isEqualTo("89005924");
        assertThat(code(2000000000)).isEqualTo("69279037");
        assertThat(code(20000000000L)).isEqualTo("65353130");
    }

    @Test
    void godtarEttStegAvvikMenIkkeBruktSteg() {
        Instant now = Instant.ofEpochSecond(1_700_000_000L);
        long step = Totp.step(now);
        String previous = Totp.code(RFC_SECRET, step - 1);
        assertThat(Totp.verify(RFC_SECRET, previous, now, 0)).hasValue(step - 1);
        assertThat(Totp.verify(RFC_SECRET, previous, now, step - 1)).isEmpty();
        assertThat(Totp.verify(RFC_SECRET, Totp.code(RFC_SECRET, step - 2), now, 0)).isEmpty();
        assertThat(Totp.verify(RFC_SECRET, "12345", now, 0)).isEmpty();
    }

    @Test
    void krypteringTalerIkkeEndringer() {
        TotpCipher cipher = new TotpCipher("");
        byte[] encrypted = cipher.encrypt(RFC_SECRET);
        assertThat(cipher.decrypt(encrypted)).isEqualTo(RFC_SECRET);
        assertThat(cipher.encrypt(RFC_SECRET)).isNotEqualTo(encrypted);
        encrypted[encrypted.length - 1] ^= 1;
        assertThatThrownBy(() -> cipher.decrypt(encrypted)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void feilNokkellengdeAvvises() {
        assertThatThrownBy(() -> new TotpCipher("a29ydA==")).hasMessageContaining("32 byte");
    }

    private static String code(long epochSeconds) {
        return Totp.code(RFC_SECRET, epochSeconds / 30, 8, "HmacSHA1");
    }
}
