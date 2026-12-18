package io.github.jamalakhras.fennas.gateway;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;

final class FileConfigStore implements ConfigStore {

    private static final String HISTORY = "config-history";
    private static final String EXTENSION = ".yaml";

    private final Path path;

    FileConfigStore(Path path) {
        this.path = path;
    }

    static Path history(Path config) {
        return config.resolveSibling(HISTORY);
    }

    @Override
    public Head head() throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        return new Head(ConfigFile.version(bytes), bytes);
    }

    @Override
    public boolean replace(String expected, String next, byte[] bytes) throws IOException {
        Head head = head();
        if (!head.version().equals(expected)) {
            return false;
        }
        Path original = ConfigFile.original(path);
        writeIfAbsent(original, head.bytes());
        Path folder = history(path);
        createHistory(folder);
        writeIfAbsent(folder.resolve(expected + EXTENSION), head.bytes());
        Path kept = folder.resolve(next + EXTENSION);
        boolean created = false;
        Path tmp = writeTempFor(path, bytes);
        try {
            created = writeIfAbsent(kept, bytes);
            if (!head().version().equals(expected)) {
                if (created) {
                    Files.deleteIfExists(kept);
                }
                return false;
            }
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            if (created) {
                Files.deleteIfExists(kept);
            }
            throw e;
        } finally {
            Files.deleteIfExists(tmp);
        }
        return true;
    }

    @Override
    public void keep(Head head) throws IOException {
        Path folder = history(path);
        createHistory(folder);
        writeIfAbsent(folder.resolve(head.version() + EXTENSION), head.bytes());
    }

    private void createHistory(Path directory) throws IOException {
        if (Files.getFileStore(path).supportsFileAttributeView(PosixFileAttributeView.class)) {
            Files.createDirectories(
                    directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectories(directory);
        }
    }

    /** Apply the source access policy to an empty, unique file before writing any configuration bytes. */
    private Path writeTempFor(Path destination, byte[] bytes) throws IOException {
        Path tmp = Files.createTempFile(destination.toAbsolutePath().getParent(), ".fennas-config-", ".tmp");
        try (FileChannel channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
            if (Files.getFileStore(path).supportsFileAttributeView(PosixFileAttributeView.class)) {
                PosixFileAttributes source = Files.readAttributes(path, PosixFileAttributes.class);
                PosixFileAttributeView target = Files.getFileAttributeView(tmp, PosixFileAttributeView.class);
                PosixFileAttributes fresh = target.readAttributes();
                if (!fresh.group().equals(source.group())) {
                    target.setGroup(source.group());
                }
                if (!fresh.owner().equals(source.owner())) {
                    target.setOwner(source.owner());
                }
                target.setPermissions(source.permissions());
            } else {
                AclFileAttributeView source = Files.getFileAttributeView(path, AclFileAttributeView.class);
                AclFileAttributeView target = Files.getFileAttributeView(tmp, AclFileAttributeView.class);
                if (source != null && target != null) {
                    if (!target.getOwner().equals(source.getOwner())) {
                        target.setOwner(source.getOwner());
                    }
                    if (!source.getAcl().equals(target.getAcl())) {
                        target.setAcl(source.getAcl());
                    }
                }
            }
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
            return tmp;
        } catch (IOException | RuntimeException failure) {
            Files.deleteIfExists(tmp);
            throw failure;
        }
    }

    private boolean writeIfAbsent(Path file, byte[] bytes) throws IOException {
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Configuration snapshot is not a regular file: " + file);
            }
            return false;
        }
        Path tmp = writeTempFor(file, bytes);
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
        }
        return true;
    }
}
