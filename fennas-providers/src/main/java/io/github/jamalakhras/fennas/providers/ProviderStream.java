package io.github.jamalakhras.fennas.providers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class ProviderStream implements AutoCloseable {

    private final int status;
    private final @Nullable String retryAfter;
    private final Lines lines;
    private final Duration gap;

    ProviderStream(int status, @Nullable String retryAfter, Lines lines, Duration gap) {
        this.status = status;
        this.retryAfter = retryAfter;
        this.lines = lines;
        this.gap = gap;
    }

    public int status() {
        return status;
    }

    public @Nullable String retryAfter() {
        return retryAfter;
    }

    public ProviderResponse whole() throws InterruptedException {
        return whole(gap);
    }

    public ProviderResponse whole(Duration remaining) throws InterruptedException {
        long deadline = System.nanoTime() + remaining.toNanos();
        StringBuilder body = new StringBuilder();
        for (String line = nextLine(deadline, true); line != null; line = nextLine(deadline, true)) {
            body.append(line).append('\n');
        }
        return new ProviderResponse(status, body.toString().getBytes(StandardCharsets.UTF_8), null, retryAfter);
    }

    public @Nullable List<String> nextEvent(Duration remaining) throws InterruptedException {
        long deadline = System.nanoTime() + remaining.toNanos();
        List<String> event = new ArrayList<>();
        while (true) {
            String line = nextLine(deadline, false);
            if (line == null) {
                return event.isEmpty() ? null : event;
            }
            if (line.isEmpty()) {
                if (!event.isEmpty()) {
                    return event;
                }
            } else {
                event.add(line);
            }
        }
    }

    private @Nullable String nextLine(long deadline, boolean includeUnterminated) throws InterruptedException {
        return lines.next(Duration.ofNanos(Math.min(gap.toNanos(), deadline - System.nanoTime())), includeUnterminated);
    }

    @Override
    public void close() {
        lines.cancel();
    }
}
