package no.aeregnskap;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.health.contributor.Status;

class OperationalHealthTest {

    @Test
    void overvakerManglendeFerskOgForeldetBackup(@TempDir Path directory) throws Exception {
        Instant now = Instant.parse("2026-12-05T10:00:00Z");
        Path marker = directory.resolve("last-success");
        assertThat(OperationalHealth.backupStatus(marker.toString(), now).getStatus()).isEqualTo(Status.DOWN);

        Files.createFile(marker);
        Instant last = now.minusSeconds(3600);
        Files.setLastModifiedTime(marker, FileTime.from(last));
        var healthy = OperationalHealth.backupStatus(marker.toString(), now);
        assertThat(healthy.getStatus()).isEqualTo(Status.UP);
        assertThat(healthy.getDetails()).containsEntry("lastSuccessful", last.toString());

        assertThat(OperationalHealth.backupStatus(marker.toString(), now.plusSeconds(100_000)).getStatus())
            .isEqualTo(Status.DOWN);
    }
}
