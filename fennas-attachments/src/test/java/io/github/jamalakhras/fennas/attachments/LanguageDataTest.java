package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.redact.AttachmentSettings;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LanguageDataTest {

    @TempDir
    Path temp;

    @Test
    void bundledEnglishMatchesItsChecksum() throws IOException, NoSuchAlgorithmException {
        try (InputStream in = LanguageData.class.getResourceAsStream("eng.traineddata")) {
            byte[] bytes = in.readAllBytes();
            assertThat(bytes).hasSize(4_113_088);
            assertThat(HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                    .isEqualTo("7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2");
        }
    }

    @Test
    void usesTheDataInPlaceWhenItIsAFile() throws IOException {
        Path data = Files.write(temp.resolve("eng.traineddata"), new byte[] {1, 2, 3});
        Path folder = LanguageData.folder(Fixtures.settings(1), data.toUri().toURL());
        assertThat(folder).isEqualTo(temp);
        try (var files = Files.list(temp)) {
            assertThat(files).containsExactly(data);
        }
    }

    @Test
    void copiesTheDataOutOfAJar() throws IOException {
        Path jar = temp.resolve("data.jar");
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream entries = new JarOutputStream(out)) {
            entries.putNextEntry(new JarEntry("x/eng.traineddata"));
            entries.write(new byte[] {4, 5, 6});
            entries.closeEntry();
        }
        URL inJar = URI.create("jar:" + jar.toUri() + "!/x/eng.traineddata").toURL();
        Path folder = LanguageData.folder(Fixtures.settings(1), inJar);
        assertThat(folder).isNotEqualTo(temp);
        assertThat(folder).startsWith(Path.of(System.getProperty("java.io.tmpdir")));
        assertThat(folder.getFileName().toString()).startsWith("fennas-tessdata");
        assertThat(folder.resolve("eng.traineddata")).hasBinaryContent(new byte[] {4, 5, 6});
    }

    @Test
    void refusesAnotherLanguageWithoutAFolder() throws IOException {
        AttachmentSettings settings = new AttachmentSettings(1, 100, false, List.of("eng", "deu"), null);
        URL bundled = temp.resolve("eng.traineddata").toUri().toURL();
        assertThatThrownBy(() -> LanguageData.folder(settings, bundled))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("fennas.attachments.languages lists [deu], so fennas.attachments.language-data"
                        + " must name a folder that holds their .traineddata files");
    }

    @Test
    void refusesAFolderWithoutTheLanguage() throws IOException {
        Files.write(temp.resolve("eng.traineddata"), new byte[] {1});
        AttachmentSettings settings = new AttachmentSettings(1, 100, false, List.of("eng", "deu"), temp);
        URL bundled = temp.resolve("eng.traineddata").toUri().toURL();
        assertThatThrownBy(() -> LanguageData.folder(settings, bundled))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("fennas.attachments.language-data has no deu.traineddata in " + temp);
    }

    @Test
    void readsLanguagesFromAFolder() throws IOException {
        Files.write(temp.resolve("eng.traineddata"), new byte[] {1});
        Files.write(temp.resolve("deu.traineddata"), new byte[] {2});
        AttachmentSettings settings = new AttachmentSettings(1, 100, false, List.of("eng", "deu"), temp);
        URL bundled = temp.resolve("eng.traineddata").toUri().toURL();
        assertThat(LanguageData.folder(settings, bundled)).isEqualTo(temp);
    }
}
