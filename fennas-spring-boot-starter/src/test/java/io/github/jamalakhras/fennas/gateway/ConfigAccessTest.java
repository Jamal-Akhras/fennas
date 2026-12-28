package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigAccessTest {
    @TempDir
    Path folder;

    @Test
    void anEditDoesNotMakeAPrivateConfigOrItsHistoryReadableByOthers() throws Exception {
        assumeTrue(Files.getFileStore(folder).supportsFileAttributeView(PosixFileAttributeView.class));
        Path file = folder.resolve("fennas.yaml");
        var mode = PosixFilePermissions.fromString("rw-------");
        Files.createFile(file, PosixFilePermissions.asFileAttribute(mode));
        Files.writeString(file, "first");
        FileConfigStore store = new FileConfigStore(file);
        var previous = store.head();
        byte[] updated = "second".getBytes(StandardCharsets.UTF_8);
        String next = ConfigFile.version(updated);
        assertThat(store.replace(previous.version(), next, updated)).isTrue();
        Path history = FileConfigStore.history(file);
        assertThat(Files.getPosixFilePermissions(file)).isEqualTo(mode);
        assertThat(Files.getPosixFilePermissions(ConfigFile.original(file))).isEqualTo(mode);
        assertThat(Files.getPosixFilePermissions(history.resolve(previous.version() + ".yaml")))
                .isEqualTo(mode);
        assertThat(Files.getPosixFilePermissions(history.resolve(next + ".yaml")))
                .isEqualTo(mode);
        assertThat(Files.getPosixFilePermissions(history)).isEqualTo(PosixFilePermissions.fromString("rwx------"));
    }
}
