package no.aeregnskap.documents;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.apache.pdfbox.Loader;

/**
 * Leser PDF-er fra andre i en egen prosess med egen minne- og tidsgrense. En liten PDF kan pakkes ut til flere GB;
 * i appen ville den fylt minnet og stoppet alt, også når den kom på e-post. Her dør bare prosessen.
 */
public final class IsolatedPdf {

    /** {@code LAYOUT} gir én linje per tekstbit: side, linje, y, høyde, x fra, x til og teksten, skilt med tabulator */
    public enum Mode { PAGES, LAYOUT, IMPORT }

    /** @param text tom når det ikke er bedt om tekst, eller PDF-en er kryptert */
    public record Result(int pages, boolean encrypted, String text) {
    }

    static final Duration TIMEOUT = Duration.ofSeconds(15);
    private static final String MEMORY = "-Xmx160m";
    /** Én om gangen, så minnebruken på serveren er forutsigbar */
    private static final Semaphore SLOT = new Semaphore(1, true);

    private IsolatedPdf() {
    }

    /** @throws IOException når PDF-en er ødelagt, for stor eller tar for lang tid */
    public static Result read(byte[] pdf, Mode mode, int maxPages, int maxText) throws IOException {
        Path folder = null;
        boolean acquired = false;
        try {
            acquired = SLOT.tryAcquire(2 * TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (!acquired) {
                throw new IOException("Andre PDF-er leses nå");
            }
            folder = Files.createTempDirectory("regnskap-pdf-");
            Files.write(folder.resolve("source.pdf"), pdf);
            run(folder, mode, maxPages, maxText);
            String result = Files.readString(folder.resolve("result.txt"), StandardCharsets.UTF_8);
            int line = result.indexOf('\n');
            String[] head = result.substring(0, line).split(" ");
            return new Result(Integer.parseInt(head[0]), Boolean.parseBoolean(head[1]), result.substring(line + 1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Avbrutt");
        } finally {
            if (acquired) {
                SLOT.release();
            }
            cleanup(folder);
        }
    }

    private static void run(Path folder, Mode mode, int maxPages, int maxText) throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            MEMORY, "-XX:MaxMetaspaceSize=64m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:+ExitOnOutOfMemoryError",
            "-Djava.awt.headless=true"));
        command.addAll(launch());
        command.addAll(List.of(mode.name(), String.valueOf(maxPages), String.valueOf(maxText)));
        var builder = new ProcessBuilder(command).directory(folder.toFile())
            .redirectInput(ProcessBuilder.Redirect.from(Path.of("/dev/null").toFile()))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD);
        // Prosessen får ingen av appens hemmeligheter
        builder.environment().clear();
        Process child = builder.start();
        try {
            if (!child.waitFor(TIMEOUT.toSeconds(), TimeUnit.SECONDS) || child.exitValue() != 0) {
                throw new IOException("PDF-en kunne ikke leses innenfor grensene");
            }
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                child.waitFor(2, TimeUnit.SECONDS);
            }
        }
    }

    /** Pakket som én jar startes prosessen med Spring Boots egen laster; ellers (tester) med bare det den trenger. */
    private static List<String> launch() throws IOException {
        String own = location(IsolatedPdf.class);
        if (own.startsWith("jar:nested:") || own.startsWith("nested:")) {
            Path jar = Path.of(System.getProperty("java.class.path")).toAbsolutePath();
            return List.of("-Dloader.main=" + PdfWorker.class.getName(), "-cp", jar.toString(),
                "org.springframework.boot.loader.launch.PropertiesLauncher");
        }
        var path = new LinkedHashSet<String>();
        try {
            for (Class<?> type : List.of(IsolatedPdf.class, Loader.class, org.apache.pdfbox.io.RandomAccessRead.class,
                org.apache.fontbox.FontBoxFont.class, org.apache.commons.logging.LogFactory.class)) {
                path.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString());
            }
        } catch (URISyntaxException e) {
            throw new IOException(e);
        }
        return List.of("-cp", String.join(System.getProperty("path.separator"), path), PdfWorker.class.getName());
    }

    private static String location(Class<?> type) {
        return type.getProtectionDomain().getCodeSource().getLocation().toString();
    }

    private static void cleanup(Path folder) {
        if (folder == null) {
            return;
        }
        try (var files = Files.walk(folder)) {
            for (var file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            // Midlertidige filer ligger under prosessens private tempområde
        }
    }
}
