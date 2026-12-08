package no.aeregnskap.purchases;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class VoucherOcr {
    private static final int PDF_PAGES = 3;
    private static final int MAX_TEXT = 100_000;
    private static final int MAX_SIDE = 6000;
    private static final long MAX_PIXELS = 16_000_000L;
    private static final Duration TIMEOUT = Duration.ofSeconds(25);

    private final boolean linuxLimits;

    VoucherOcr(@Value("${regnskap.ocr.linux-limits:false}") boolean linuxLimits) {
        this.linuxLimits = linuxLimits;
    }

    /** Kalles under den samme avlesingsplassen som PDF-tekst, så bare én fil behandles om gangen. */
    VoucherSuggestion read(String type, String filename, byte[] bytes, int pages, TextVoucherReader.Buyer buyer) {
        var read = recognize(type, filename, bytes, pages, buyer);
        return read.fields().isEmpty() ? read.as(VoucherKind.fromFile(filename, type, bytes.length)) : read;
    }

    private VoucherSuggestion recognize(String type, String filename, byte[] bytes, int pages, TextVoucherReader.Buyer buyer) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        boolean pdf = "application/pdf".equals(type);
        Path folder = null;
        try {
            if (!pdf && !supportedImage(bytes)) {
                return unavailable("Bildet er ugyldig eller for stort for tekstgjenkjenning. Fyll inn bilaget manuelt.");
            }
            if (pdf && pages > PDF_PAGES) {
                return unavailable("Tekstgjenkjenning av skannede PDF-er støtter opptil tre sider.");
            }
            folder = Files.createTempDirectory("regnskap-ocr-");
            List<Path> images;
            if (pdf) {
                Files.write(folder.resolve("source.pdf"), bytes);
                run(folder, deadline, "raster.log", "pdftoppm", "-q", "-f", "1", "-l", Integer.toString(pages),
                    "-scale-to", "2600", "-png", "source.pdf", "page");
                try (var files = Files.list(folder)) {
                    images = files.filter(file -> file.getFileName().toString().matches("page-\\d+\\.png")).sorted().toList();
                }
            } else {
                var image = folder.resolve("source." + ("image/png".equals(type) ? "png" : "jpg"));
                Files.write(image, bytes);
                images = List.of(image);
            }

            var result = new StringBuilder();
            for (var image : images) {
                run(folder, deadline, "recognized.txt", "tesseract", image.getFileName().toString(), "stdout",
                    "-l", "nor+eng", "--oem", "1", "--psm", "6");
                var recognized = folder.resolve("recognized.txt");
                if (Files.size(recognized) > MAX_TEXT - result.length()) {
                    return unavailable("Tekstgjenkjenningen ga for mye tekst. Fyll inn bilaget manuelt.");
                }
                result.append(Files.readString(recognized)).append('\n');
            }
            if (result.toString().isBlank()) {
                return unavailable("Fant ingen tydelig tekst i bilaget. Fyll inn bilaget manuelt.");
            }
            var page = PageText.fromPlain(result.toString());
            var heuristic = TextVoucherReader.read(page, "OCR", buyer);
            var warnings = new ArrayList<>(heuristic.warnings());
            warnings.addFirst("Teksten er gjenkjent fra et bilde. Kontroller hvert tall, dato og kontonummer mot originalen.");
            return new VoucherSuggestion("OCR", VoucherKind.fromText(filename, page, heuristic), heuristic.fields(), heuristic.lines(),
                List.copyOf(warnings));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unavailable("Tekstgjenkjenningen ble avbrutt.");
        } catch (IOException | IllegalArgumentException e) {
            return unavailable("Tekstgjenkjenningen kunne ikke fullføres innenfor grensene. Fyll inn bilaget manuelt.");
        } finally {
            cleanup(folder);
        }
    }

    private static boolean supportedImage(byte[] bytes) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return false;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                long width = reader.getWidth(0);
                long height = reader.getHeight(0);
                return width > 0 && height > 0 && width <= MAX_SIDE && height <= MAX_SIDE && width * height <= MAX_PIXELS;
            } finally {
                reader.dispose();
            }
        }
    }

    /** Kjører et program med tidsgrense, tomt miljø og (i produksjon) grenser for minne og filstørrelse */
    void run(Path folder, long deadline, String output, String... command) throws IOException, InterruptedException {
        if (deadline - System.nanoTime() <= 0) throw new IOException("Tidsgrensen for OCR er nådd");
        var args = new ArrayList<String>();
        if (linuxLimits) {
            args.addAll(List.of("/bin/sh", "-c", "ulimit -v 460800 && ulimit -f 32768 && exec \"$@\"", "voucher-ocr"));
        }
        args.addAll(List.of(command));
        var builder = new ProcessBuilder(args).directory(folder.toFile())
            .redirectInput(ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()))
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .redirectOutput(folder.resolve(output).toFile());
        var env = builder.environment();
        String path = env.get("PATH");
        env.clear();
        if (path != null) env.put("PATH", path);
        env.put("TMPDIR", folder.toString());
        env.put("OMP_THREAD_LIMIT", "1");
        env.put("LC_ALL", "C");
        var child = builder.start();
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0 || !child.waitFor(remaining, TimeUnit.NANOSECONDS) || child.exitValue() != 0) {
                throw new IOException("Ufullstendig OCR-prosess");
            }
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                child.waitFor(1, TimeUnit.SECONDS);
            }
        }
    }

    private static VoucherSuggestion unavailable(String warning) {
        return VoucherSuggestion.unavailable("OCR", warning);
    }

    static void cleanup(Path folder) {
        if (folder == null) return;
        try (var files = Files.walk(folder)) {
            for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
        } catch (IOException e) {
            // Midlertidige filer ligger under prosessens private tempområde.
        }
    }
}
