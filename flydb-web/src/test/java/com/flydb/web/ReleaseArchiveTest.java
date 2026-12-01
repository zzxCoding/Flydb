package com.flydb.web;

import com.flydb.runtime.config.ConfigurationDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.zip.*;
import static org.assertj.core.api.Assertions.*;

class ReleaseArchiveTest {
    @TempDir Path dir;
    @Test void pinsTheArchiveBeforeMakingScriptsVisible() throws Exception {
        Path source = dir.resolve("release.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(source))) {
            zip.putNextEntry(new ZipEntry("./"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("orders/V1__init.sql"));
            zip.write("SELECT 1;".getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
        }
        String hash = ConfigurationDocument.digest(Files.readAllBytes(source));
        ReleaseArchive archive = new ReleaseArchive(dir);
        assertThatThrownBy(() -> archive.materialize(source,hash.substring(1)+"x")).isInstanceOf(WebException.class);
        Path result = archive.materialize(source,hash);
        assertThat(result.resolve("orders/V1__init.sql")).hasContent("SELECT 1;");
        Files.delete(source);
        assertThat(archive.materialize(source,hash)).isEqualTo(result);
    }
}
