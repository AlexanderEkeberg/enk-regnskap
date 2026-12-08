package no.aeregnskap.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

class IsolatedPdfTest {

    @Test
    void leserSiderOgTekst() throws IOException {
        var out = new ByteArrayOutputStream();
        try (var pdf = new PDDocument()) {
            for (int i = 1; i <= 2; i++) {
                var page = new PDPage();
                pdf.addPage(page);
                try (var content = new PDPageContentStream(pdf, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    content.newLineAtOffset(50, 700);
                    content.showText("Faktura på kjøp " + i);
                    content.endText();
                }
            }
            pdf.save(out);
        }
        byte[] bytes = out.toByteArray();
        var all = IsolatedPdf.read(bytes, IsolatedPdf.Mode.LAYOUT, 10, 1000);
        assertThat(all.pages()).isEqualTo(2);
        assertThat(all.encrypted()).isFalse();
        assertThat(all.text()).contains("Faktura på kjøp 1", "Faktura på kjøp 2");
        assertThat(IsolatedPdf.read(bytes, IsolatedPdf.Mode.LAYOUT, 1, 1000).text()).contains("kjøp 1").doesNotContain("kjøp 2");
        assertThat(IsolatedPdf.read(bytes, IsolatedPdf.Mode.PAGES, 0, 0).text()).isEmpty();
        assertThatThrownBy(() -> IsolatedPdf.read(bytes, IsolatedPdf.Mode.LAYOUT, 10, 5)).isInstanceOf(IOException.class);
    }

    @Test
    void ødelagtPdfGirFeil() {
        assertThatThrownBy(() -> IsolatedPdf.read("%PDF-1.4 tull".getBytes(StandardCharsets.US_ASCII), IsolatedPdf.Mode.PAGES, 0, 0))
            .isInstanceOf(IOException.class);
    }

    /** Rundt 1 MB som pakkes ut til 1 GB. I appen fylte en slik fil minnet. */
    @Test
    void pdfSomPakkesUtTilEnormStørrelseStopperBarePdfProsessen() throws IOException {
        byte[] bomb = bomb(1024);
        assertThat(bomb.length).isLessThan(3 * 1024 * 1024);
        assertThat(IsolatedPdf.read(bomb, IsolatedPdf.Mode.PAGES, 0, 0).pages()).isEqualTo(1);
        assertThatThrownBy(() -> IsolatedPdf.read(bomb, IsolatedPdf.Mode.IMPORT, 1, 0)).isInstanceOf(IOException.class);
    }

    private static byte[] bomb(int megabytes) throws IOException {
        var packed = new ByteArrayOutputStream();
        byte[] spaces = " ".repeat(1024 * 1024).getBytes(StandardCharsets.US_ASCII);
        try (var deflate = new DeflaterOutputStream(packed, new Deflater(Deflater.BEST_COMPRESSION))) {
            for (int i = 0; i < megabytes; i++) {
                deflate.write(spaces);
            }
        }
        var pdf = new ByteArrayOutputStream();
        pdf.write(("""
            %%PDF-1.4
            1 0 obj
            << /Type /Catalog /Pages 2 0 R >>
            endobj
            2 0 obj
            << /Type /Pages /Kids [3 0 R] /Count 1 >>
            endobj
            3 0 obj
            << /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R >>
            endobj
            4 0 obj
            << /Length %d /Filter /FlateDecode >>
            stream
            """.formatted(packed.size())).getBytes(StandardCharsets.US_ASCII));
        packed.writeTo(pdf);
        pdf.write("\nendstream\nendobj\ntrailer\n<< /Size 5 /Root 1 0 R >>\n%%EOF".getBytes(StandardCharsets.US_ASCII));
        return pdf.toByteArray();
    }
}
