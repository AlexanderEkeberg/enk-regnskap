package no.aeregnskap.purchases;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.springframework.stereotype.Component;

import no.aeregnskap.documents.IsolatedPdf;

/**
 * Forhåndsvisning av PDF-bilag som bilder, så originalen kan vises ved siden av feltene uten å åpne en ny fane.
 * Leverandørens PDF vises aldri direkte i appen: pdftoppm gjør én side om til PNG i en egen prosess med
 * tidsgrense og (i produksjon) grenser for minne og filstørrelse, som ved OCR. Én side om gangen holder minnet lavt.
 */
@Component
class VoucherPreview {
    static final int MAX_PAGES = 10;
    private static final int MAX_PDF_BYTES = 10 * 1024 * 1024;
    private static final Duration TIMEOUT = Duration.ofSeconds(15);
    private final Semaphore slots = new Semaphore(1);
    private final VoucherOcr process;

    VoucherPreview(VoucherOcr process) {
        this.process = process;
    }

    /** Antall sider som kan vises, eller 0 når PDF-en ikke kan forhåndsvises (for stor, kryptert, ødelagt) */
    static int pages(byte[] pdf) {
        if (pdf.length > MAX_PDF_BYTES) {
            return 0;
        }
        try {
            var doc = IsolatedPdf.read(pdf, IsolatedPdf.Mode.PAGES, 0, 0);
            return doc.encrypted() ? 0 : Math.min(doc.pages(), MAX_PAGES);
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** PNG av siden (1 er første side), eller tom når den ikke kan lages innenfor grensene. {@code small} gir miniatyr til listen. */
    Optional<byte[]> render(byte[] pdf, int page, boolean small) {
        if (page < 1 || page > MAX_PAGES || pdf.length > MAX_PDF_BYTES) {
            return Optional.empty();
        }
        boolean acquired = false;
        Path folder = null;
        try {
            acquired = slots.tryAcquire(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (!acquired) {
                return Optional.empty();
            }
            long deadline = System.nanoTime() + TIMEOUT.toNanos();
            folder = Files.createTempDirectory("regnskap-preview-");
            Files.write(folder.resolve("source.pdf"), pdf);
            String p = Integer.toString(page);
            process.run(folder, deadline, "raster.log", "pdftoppm", "-q", "-f", p, "-l", p, "-scale-to", small ? "200" : "2200", "-png",
                "-singlefile", "source.pdf", "page");
            Path image = folder.resolve("page.png");
            return Files.exists(image) ? Optional.of(Files.readAllBytes(image)) : Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        } finally {
            if (acquired) {
                slots.release();
            }
            VoucherOcr.cleanup(folder);
        }
    }
}
