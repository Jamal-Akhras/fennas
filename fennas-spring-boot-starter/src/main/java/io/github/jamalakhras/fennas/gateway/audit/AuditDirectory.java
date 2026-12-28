package io.github.jamalakhras.fennas.gateway.audit;

import io.github.jamalakhras.fennas.core.audit.AuditEntry;
import io.github.jamalakhras.fennas.core.audit.AuditRecord;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustment;
import io.github.jamalakhras.fennas.core.audit.Seal;
import io.github.jamalakhras.fennas.core.audit.TrailVerifier;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.PublicKey;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

public final class AuditDirectory {

    private static final Pattern FILE_NAME = Pattern.compile("fennas-audit-(\\d{8})\\.jsonl");

    private AuditDirectory() {}

    public static List<Path> files(Path directory) throws IOException {
        try (Stream<Path> entries = Files.list(directory)) {
            return entries.filter(path ->
                            FILE_NAME.matcher(path.getFileName().toString()).matches())
                    .sorted()
                    .toList();
        }
    }

    public static TrailVerifier.Report verify(Path directory, PublicKey publicKey) throws IOException {
        return verify(directory, List.of(publicKey));
    }

    public static TrailVerifier.Report verify(Path directory, Collection<PublicKey> trustedPublicKeys)
            throws IOException {
        return verify(directory, trustedPublicKeys, null);
    }

    /** Streams the exact bytes verified here. Corrections may be used only if this method completes successfully. */
    static void verifiedUsageEntries(Path directory, Collection<PublicKey> keys, Consumer<AuditEntry> each)
            throws IOException {
        verify(directory, keys, each);
    }

    private static TrailVerifier.Report verify(
            Path directory, Collection<PublicKey> trustedPublicKeys, @Nullable Consumer<AuditEntry> each)
            throws IOException {
        TrailVerifier verifier = new TrailVerifier(trustedPublicKeys);
        boolean[] includesAdjustments = {false};
        for (Path file : files(directory)) {
            verifier.startFile(file.getFileName().toString());
            read(file, (number, text, torn) -> {
                if (torn) {
                    verifier.tornLine(number);
                    return;
                }
                AuditEntry entry;
                try {
                    entry = AuditJson.read(text);
                } catch (IllegalArgumentException e) {
                    if (each != null) {
                        throw new UnreadableLine(file, number, e);
                    }
                    verifier.unreadable(number, String.valueOf(e.getMessage()));
                    return;
                }
                verifier.entry(number, entry);
                if (each != null) {
                    includesAdjustments[0] |= entry instanceof ChargeAdjustment;
                    each.accept(entry);
                }
            });
        }
        TrailVerifier.Report report = verifier.finish();
        // Keep legacy summary behavior for trails that have no corrections.
        if (includesAdjustments[0] && !report.intact()) {
            throw new IOException("Could not authenticate usage corrections: "
                    + report.failures().getFirst());
        }
        return report;
    }

    public static void records(Path directory, Consumer<AuditRecord> each) throws IOException {
        records(directory, Long.MAX_VALUE, each);
    }

    static void records(Path directory, long entryLimit, Consumer<AuditRecord> each) throws IOException {
        entries(
                directory,
                entry -> {
                    if (entry instanceof AuditRecord record) {
                        each.accept(record);
                    }
                },
                () -> {},
                entryLimit);
    }

    static void entries(Path directory, Consumer<AuditEntry> each, Runnable endSegment) throws IOException {
        entries(directory, each, endSegment, Long.MAX_VALUE);
    }

    private static void entries(Path directory, Consumer<AuditEntry> each, Runnable endSegment, long entryLimit)
            throws IOException {
        long remaining = entryLimit;
        for (Path file : files(directory)) {
            if (remaining == 0) {
                break;
            }
            remaining -= read(file, remaining, (number, text, torn) -> {
                if (torn) {
                    return;
                }
                AuditEntry entry;
                try {
                    entry = AuditJson.read(text);
                } catch (IllegalArgumentException e) {
                    throw new UnreadableLine(file, number, e);
                }
                each.accept(entry);
            });
            endSegment.run();
        }
        if (entryLimit != Long.MAX_VALUE && remaining != 0) {
            throw new IOException("The audit trail ends before the published usage position");
        }
    }

    public static final class UnreadableLine extends IllegalStateException {
        private static final long serialVersionUID = 1L;

        private UnreadableLine(Path file, long number, IllegalArgumentException cause) {
            super("Line " + number + " of " + file + " cannot be read; run audit verify to check the trail", cause);
        }
    }

    public static long follow(Path file, long from, int maxBytes, Consumer<AuditEntry> each) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = channel.size();
            if (from > size) {
                throw new IllegalArgumentException("Offset " + from + " is past the end of " + file);
            }
            int length = (int) Math.min(maxBytes, size - from);
            ByteBuffer buffer = ByteBuffer.allocate(length);
            int read = 0;
            while (read >= 0 && buffer.hasRemaining()) {
                read = channel.read(buffer, from + buffer.position());
            }
            byte[] bytes = buffer.array();
            int end = length;
            while (end > 0 && bytes[end - 1] != '\n') {
                end--;
            }
            if (end == 0) {
                return length == maxBytes ? from + length : from;
            }
            new String(bytes, 0, end, StandardCharsets.UTF_8)
                    .lines()
                    .filter(line -> !line.isBlank())
                    .map(AuditDirectory::entry)
                    .flatMap(Optional::stream)
                    .forEach(each);
            return from + end;
        }
    }

    static Optional<Seal> lastSeal(Path directory) throws IOException {
        for (Path file : files(directory).reversed()) {
            AtomicReference<@Nullable Seal> last = new AtomicReference<>();
            read(file, (number, text, torn) -> {
                if (!torn) {
                    entry(text)
                            .filter(Seal.class::isInstance)
                            .map(Seal.class::cast)
                            .ifPresent(last::set);
                }
            });
            Seal seal = last.get();
            if (seal != null) {
                return Optional.of(seal);
            }
        }
        return Optional.empty();
    }

    static Path nextFile(Path directory) throws IOException {
        int last = 0;
        for (Path file : files(directory)) {
            Matcher matcher = FILE_NAME.matcher(file.getFileName().toString());
            if (matcher.matches()) {
                last = Math.max(last, Integer.parseInt(matcher.group(1)));
            }
        }
        return directory.resolve("fennas-audit-%08d.jsonl".formatted(last + 1));
    }

    private static void read(Path file, Lines lines) throws IOException {
        read(file, Long.MAX_VALUE, lines);
    }

    /** Counts complete entries only: a torn final line never advanced the writer's published position. */
    private static long read(Path file, long limit, Lines lines) throws IOException {
        var decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = channel.size();
            boolean torn = !endsWithNewline(channel, size);
            BufferedReader reader = new BufferedReader(new InputStreamReader(upTo(channel, size), decoder));
            long number = 0;
            String line = reader.readLine();
            while (line != null) {
                number++;
                String next = number < limit || torn ? reader.readLine() : null;
                boolean incomplete = next == null && torn;
                lines.line(number, line, incomplete);
                if (incomplete || number == limit) {
                    return incomplete ? number - 1 : number;
                }
                line = next;
            }
            return number;
        }
    }

    private static boolean endsWithNewline(FileChannel channel, long size) throws IOException {
        if (size == 0) {
            return true;
        }
        ByteBuffer last = ByteBuffer.allocate(1);
        channel.read(last, size - 1);
        return last.get(0) == '\n';
    }

    private static InputStream upTo(FileChannel channel, long size) {
        InputStream in = Channels.newInputStream(channel);
        return new InputStream() {

            private long left = size;

            @Override
            public int read() throws IOException {
                if (left <= 0) {
                    return -1;
                }
                int b = in.read();
                if (b >= 0) {
                    left--;
                }
                return b;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                if (left <= 0) {
                    return -1;
                }
                int read = in.read(buffer, offset, (int) Math.min(length, left));
                if (read > 0) {
                    left -= read;
                }
                return read;
            }
        };
    }

    private static Optional<AuditEntry> entry(String text) {
        try {
            return Optional.of(AuditJson.read(text));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private interface Lines {

        void line(long number, String text, boolean torn);
    }
}
