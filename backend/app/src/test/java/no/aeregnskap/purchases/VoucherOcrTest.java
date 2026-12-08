package no.aeregnskap.purchases;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

class VoucherOcrTest {
    private static final TextVoucherReader.Buyer BUYER = new TextVoucherReader.Buyer(null, null, java.util.Set.of());

    @Test
    void avviserUgyldigBildeUtenAaStarteEnProsess() {
        var result = new VoucherOcr(false).read("image/png", "bilde.png", new byte[] {1, 2, 3}, 1, BUYER);
        assertThat(result.fields()).isEmpty();
        assertThat(result.warnings()).anyMatch(warning -> warning.contains("ugyldig"));
    }

    @Test
    void leserTekstMedTesseract() throws Exception {
        assumeTrue(Boolean.getBoolean("regnskap.test.ocr"), "Krever lokal Tesseract med norsk og engelsk modell");
        var image = new BufferedImage(1300, 360, BufferedImage.TYPE_INT_RGB);
        var canvas = image.createGraphics();
        try {
            canvas.setColor(Color.WHITE);
            canvas.fillRect(0, 0, image.getWidth(), image.getHeight());
            canvas.setColor(Color.BLACK);
            canvas.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            canvas.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 42));
            canvas.drawString("Fakturanummer OCR-73", 70, 100);
            canvas.drawString("Fakturadato 04.12.2026", 70, 175);
            canvas.drawString("Totalbeløp 1250,00 NOK", 70, 250);
        } finally {
            canvas.dispose();
        }
        try (var out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            var result = new VoucherOcr(false).read("image/png", "bilde.png", out.toByteArray(), 1, BUYER);
            assertThat(result.fields()).as("Avlesing: %s", result.warnings()).containsKeys("invoiceNumber", "grossTotal");
            assertThat(result.fields().get("invoiceNumber").value()).isEqualTo("OCR-73");
            assertThat(result.fields().get("grossTotal").value()).isEqualTo("1250.00");
        }
    }
}
