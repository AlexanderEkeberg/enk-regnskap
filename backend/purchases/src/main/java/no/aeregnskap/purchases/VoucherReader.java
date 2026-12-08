package no.aeregnskap.purchases;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import no.aeregnskap.documents.IsolatedPdf;

@Component
class VoucherReader {
    private static final int MAX_PDF_BYTES = 5 * 1024 * 1024;
    private static final int MAX_PAGES = 10;
    /** Med plassering blir teksten rundt fire ganger så lang */
    private static final int MAX_LAYOUT = 400_000;
    private final Semaphore slots = new Semaphore(1, true);
    private final VoucherOcr ocr;

    VoucherReader(VoucherOcr ocr) {
        this.ocr = ocr;
    }

    /** @param fields {@code false} gir bare hva vedlegget er, uten forslag til felt */
    record Settings(TextVoucherReader.Buyer buyer, boolean ocr, boolean fields) { }

    /**
     * Leser bilaget og vurderer hva det er. Filen kommer fra andre: teksten brukes bare som data, og ingen lenker følges.
     *
     * @param wait hvor lenge vi venter på at et annet bilag blir ferdig lest
     */
    VoucherSuggestion read(String type, String filename, byte[] bytes, Settings settings, Duration wait) {
        boolean acquired = false;
        try {
            acquired = slots.tryAcquire(wait.toMillis(), TimeUnit.MILLISECONDS);
            if (!acquired) {
                return VoucherSuggestion.unavailable("BUSY", "Et annet bilag leses nå. Prøv igjen om litt.");
            }
            var result = switch (type) {
                case "application/xml" -> EhfVoucherReader.read(bytes, settings.buyer().org());
                case "application/pdf" -> readPdf(filename, bytes, settings);
                default -> settings.ocr() ? ocr.read(type, filename, bytes, 1, settings.buyer())
                    : VoucherSuggestion.unavailable("IMAGE", "Bildet krever tekstgjenkjenning. Du kan fylle inn bilaget manuelt.")
                        .as(VoucherKind.fromFile(filename, type, bytes.length));
            };
            return settings.fields() ? result : new VoucherSuggestion(result.source(), result.kind(), Map.of(), List.of(), List.of());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return VoucherSuggestion.unavailable("BUSY", "Avlesingen ble avbrutt. Prøv igjen.");
        } finally {
            if (acquired) {
                slots.release();
            }
        }
    }

    private VoucherSuggestion readPdf(String filename, byte[] bytes, Settings settings) {
        var unknown = VoucherKind.fromFile(filename, "application/pdf", bytes.length);
        if (bytes.length > MAX_PDF_BYTES) {
            return VoucherSuggestion.unavailable("PDF", "PDF-en er for stor for avlesing. Fyll inn bilaget manuelt.").as(unknown);
        }
        int pages;
        try {
            var pdf = IsolatedPdf.read(bytes, IsolatedPdf.Mode.LAYOUT, MAX_PAGES, MAX_LAYOUT);
            if (pdf.encrypted()) {
                return VoucherSuggestion.unavailable("PDF", "PDF-en er låst med passord. Fyll inn bilaget manuelt.").as(unknown);
            }
            pages = pdf.pages();
            if (!pdf.text().isBlank()) {
                var page = PageText.fromLayout(pdf.text());
                var read = TextVoucherReader.read(page, "PDF", settings.buyer());
                if (pages > MAX_PAGES) {
                    var warnings = new ArrayList<>(read.warnings());
                    warnings.addFirst("Bilaget har " + pages + " sider. Bare de første " + MAX_PAGES + " er lest.");
                    read = new VoucherSuggestion(read.source(), read.fields(), read.lines(), List.copyOf(warnings));
                }
                return read.as(VoucherKind.fromText(filename, page, read));
            }
        } catch (IOException | IllegalArgumentException e) {
            return VoucherSuggestion.unavailable("PDF", "PDF-teksten kunne ikke leses. Fyll inn bilaget manuelt.").as(unknown);
        }
        return settings.ocr() ? ocr.read("application/pdf", filename, bytes, pages, settings.buyer())
            : VoucherSuggestion.unavailable("PDF", "PDF-en har ingen lesbar tekst. Fyll inn bilaget manuelt.").as(unknown);
    }
}
