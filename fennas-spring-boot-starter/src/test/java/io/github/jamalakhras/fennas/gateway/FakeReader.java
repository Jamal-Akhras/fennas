package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentReader;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

final class FakeReader implements AttachmentReader {

    @FunctionalInterface
    interface Reading {
        AttachmentText get() throws InterruptedException;
    }

    static final AttachmentText NOTHING = new AttachmentText(List.of(), List.of(List.of()));

    private final Map<String, Reading> readings = new ConcurrentHashMap<>();
    private final Map<String, Reading> coverings = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger covered = new AtomicInteger();
    private final AtomicInteger running = new AtomicInteger();
    private volatile boolean interrupted;

    static AttachmentText text(String... words) {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < words.length; i++) {
            parts.add(i == words.length - 1 ? words[i] : words[i] + " ");
        }
        return text(List.of(parts), words);
    }

    static AttachmentText text(List<List<String>> candidates, String... words) {
        List<AttachmentText.Word> read = new ArrayList<>();
        for (String word : words) {
            read.add(new AttachmentText.Word(word, 0, new AttachmentText.Box(0, 0, 0, 10, 10)));
        }
        return new AttachmentText(read, candidates);
    }

    static Reading after(Duration time) {
        return () -> {
            Thread.sleep(time);
            return NOTHING;
        };
    }

    static Reading until(CountDownLatch release) {
        return () -> {
            release.await();
            return NOTHING;
        };
    }

    static Reading stubbornFor(Duration time) {
        return () -> {
            long end = System.nanoTime() + time.toNanos();
            while (System.nanoTime() < end) {
                Thread.onSpinWait();
            }
            return NOTHING;
        };
    }

    FakeReader on(String data, AttachmentText text) {
        return on(data, () -> text);
    }

    FakeReader on(String data, Reading reading) {
        readings.put(data, reading);
        return this;
    }

    FakeReader coveringOn(String data, Reading reading) {
        coverings.put(data, reading);
        return this;
    }

    int calls() {
        return calls.get();
    }

    int covered() {
        return covered.get();
    }

    int running() {
        return running.get();
    }

    boolean interrupted() {
        return interrupted;
    }

    @Override
    public AttachmentText read(Attachment attachment, Instant deadline) {
        calls.incrementAndGet();
        running.incrementAndGet();
        try {
            return readings.getOrDefault(attachment.data(), () -> NOTHING).get();
        } catch (InterruptedException e) {
            interrupted = true;
            throw new UnreadableAttachmentException(UnreadableAttachmentException.Reason.OUT_OF_TIME, "interrupted");
        } finally {
            running.decrementAndGet();
        }
    }

    @Override
    public Attachment cover(Attachment attachment, List<Cover> covers, Instant deadline) {
        covered.incrementAndGet();
        running.incrementAndGet();
        try {
            coverings.getOrDefault(attachment.data(), () -> NOTHING).get();
            return new Attachment(attachment.path(), attachment.mediaType(), "covered:" + attachment.data());
        } catch (InterruptedException e) {
            interrupted = true;
            throw new UnreadableAttachmentException(UnreadableAttachmentException.Reason.OUT_OF_TIME, "interrupted");
        } finally {
            running.decrementAndGet();
        }
    }

    @Override
    public void close() {}
}
