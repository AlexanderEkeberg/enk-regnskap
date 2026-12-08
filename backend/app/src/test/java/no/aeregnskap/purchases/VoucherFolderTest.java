package no.aeregnskap.purchases;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;

import org.junit.jupiter.api.Test;

import no.aeregnskap.documents.Documents;
import no.aeregnskap.documents.IsolatedPdf;

/**
 * Leser alle filene i en mappe på egen maskin og viser hva appen finner. Filene skal aldri inn i Git.
 * Kjør: {@code mvn -pl app -am test -Dtest=VoucherFolderTest -Dsurefire.failIfNoSpecifiedTests=false -DargLine="-Dregnskap.test.fakturaer=/mappe"}
 */
class VoucherFolderTest {

    @Test
    void visAvlesingen() throws Exception {
        String folder = System.getProperty("regnskap.test.fakturaer");
        assumeTrue(folder != null, "Krever en mappe med fakturaer");
        var reader = new VoucherReader(new VoucherOcr(false));
        var settings = new VoucherReader.Settings(new TextVoucherReader.Buyer(null, null, Set.of()), false, true);
        try (var files = Files.walk(Path.of(folder))) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                byte[] content = Files.readAllBytes(file);
                String type = Documents.contentType(content);
                if (type == null) continue;
                var read = reader.read(type, file.getFileName().toString(), content, settings, Duration.ofSeconds(20));
                assertThat(read).isNotNull();
                System.out.println("@@ " + file.getFileName() + " " + read.kind() + " " + read.source());
                if (Boolean.getBoolean("regnskap.test.tekst") && type.equals("application/pdf")) {
                    IsolatedPdf.read(content, IsolatedPdf.Mode.LAYOUT, 10, 400_000).text().lines().forEach(line -> System.out.println("@T " + line));
                }
                read.fields().forEach((key, field) -> System.out.println("@@    " + key + " = " + field.value() + " (" + field.confidence() + ")"));
                read.lines().forEach(line -> System.out.println("@@    linje " + line));
                read.warnings().forEach(warning -> System.out.println("@@    ! " + warning));
            }
        }
    }
}
