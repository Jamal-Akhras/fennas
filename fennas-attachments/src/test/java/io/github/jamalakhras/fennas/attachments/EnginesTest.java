package io.github.jamalakhras.fennas.attachments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.attachments.Engines.OcrWord;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import java.awt.image.BufferedImage;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class EnginesTest {

    private static final BufferedImage TWO_LINES =
            Fixtures.gray(Fixtures.text(900, 300, 44, "Hello world", "Second line"));

    private static Engines engines(int threads) {
        return new Engines(threads, Fixtures.dataFolder(), List.of("eng"));
    }

    private static Instant soon() {
        return Instant.now().plusSeconds(60);
    }

    @Test
    void readsWordsWithBoxesAndLineStarts() {
        try (Engines engines = engines(1)) {
            List<OcrWord> words = engines.read(TWO_LINES, soon());
            assertThat(words).extracting(OcrWord::text).containsExactly("Hello", "world", "Second", "line");
            assertThat(words).extracting(OcrWord::line).containsExactly(0, 0, 1, 1);
            OcrWord first = words.getFirst();
            OcrWord third = words.get(2);
            assertThat(first.left()).isLessThan(first.right());
            assertThat(first.top()).isLessThan(first.bottom());
            assertThat(third.top()).isGreaterThan(first.bottom() - 10);
            assertThat(words.get(1).left()).isGreaterThan(first.right() - 1);
        }
    }

    @Test
    void readsTheSameImageTheSameWayTwice() {
        try (Engines engines = engines(1)) {
            assertThat(engines.read(TWO_LINES, soon())).isEqualTo(engines.read(TWO_LINES, soon()));
        }
    }

    @Test
    void fourThreadsReadAtOnce() throws Exception {
        try (Engines engines = engines(4);
                ExecutorService pool = Executors.newFixedThreadPool(4)) {
            List<OcrWord> expected = engines.read(TWO_LINES, soon());
            List<Future<List<OcrWord>>> reads = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                reads.add(pool.submit(() -> engines.read(TWO_LINES, soon())));
            }
            for (Future<List<OcrWord>> read : reads) {
                assertThat(read.get()).isEqualTo(expected);
            }
        }
    }

    @Test
    void usesModeThree() {
        try (Engines engines = engines(1)) {
            engines.read(TWO_LINES, soon());
            assertThat(engines.pageSegMode()).isEqualTo(3);
        }
    }

    @Test
    void stopsAnOrdinaryReadAtTheDeadline() {
        BufferedImage page =
                Fixtures.gray(Fixtures.text(2576, 1600, 30, "one two three", "four five six", "seven eight nine"));
        try (Engines engines = engines(1)) {
            // Measure the read, not the first engine's language data initialization.
            engines.read(TWO_LINES, soon());
            Instant started = Instant.now();
            try {
                engines.read(page, started.plusMillis(50));
            } catch (UnreadableAttachmentException e) {
                assertThat(e.reason()).isEqualTo(Reason.OUT_OF_TIME);
            }
            assertThat(Duration.between(started, Instant.now())).isLessThan(Duration.ofSeconds(1));
        }
    }

    @Test
    void createsNoMoreEnginesThanThreads() throws Exception {
        try (Engines engines = engines(2);
                ExecutorService pool = Executors.newFixedThreadPool(4)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<List<OcrWord>>> reads = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                reads.add(pool.submit(() -> {
                    start.await();
                    return engines.read(TWO_LINES, soon());
                }));
            }
            start.countDown();
            for (Future<List<OcrWord>> read : reads) {
                read.get();
            }
            assertThat(engines.created()).isBetween(1, 2);
        }
    }

    @Test
    void givesUpWaitingForAnEngineAtTheDeadlineOrWhenInterrupted() throws Exception {
        try (Engines engines = engines(1);
                ExecutorService pool = Executors.newSingleThreadExecutor()) {
            engines.read(TWO_LINES, soon());
            Future<?> busy = pool.submit(() -> engines.read(Fixtures.noise(2576, 3), soon()));
            Thread.sleep(300);
            Fixtures.assertUnreadable(
                    () -> engines.read(TWO_LINES, Instant.now().plusMillis(200)),
                    Reason.OUT_OF_TIME,
                    "ran out of time");
            Thread.currentThread().interrupt();
            Fixtures.assertUnreadable(() -> engines.read(TWO_LINES, soon()), Reason.OUT_OF_TIME, "ran out of time");
            assertThat(Thread.interrupted()).isTrue();
            busy.get();
        }
    }

    @Test
    void letsAReadFinishWhenTheEnginesAreClosedUnderIt() throws Exception {
        Engines engines = engines(1);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<List<OcrWord>> read = pool.submit(() -> engines.read(Fixtures.noise(2000, 5), soon()));
            Instant giveUp = Instant.now().plusSeconds(30);
            while (engines.created() < 1 && Instant.now().isBefore(giveUp)) {
                Thread.sleep(5);
            }
            assertThat(engines.created()).isEqualTo(1);
            engines.close();
            try {
                assertThat(read.get(60, TimeUnit.SECONDS)).isNotNull();
            } catch (ExecutionException e) {
                assertThat(e.getCause()).isInstanceOfSatisfying(UnreadableAttachmentException.class, unreadable -> {
                    assertThat(unreadable.reason()).isEqualTo(Reason.OUT_OF_TIME);
                });
            }
        }
    }

    @Test
    void refusesAReadAfterItIsClosed() {
        Engines engines = engines(1);
        engines.read(TWO_LINES, soon());
        engines.close();
        assertThatThrownBy(() -> engines.read(TWO_LINES, soon()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("The reader is closed");
    }

    @Test
    void closesTwice() {
        Engines engines = engines(1);
        engines.read(TWO_LINES, soon());
        engines.close();
        assertThatCode(engines::close).doesNotThrowAnyException();
    }

    @Test
    void failsAReadWhoseDeadlineHasPassed() {
        try (Engines engines = engines(1)) {
            Fixtures.assertUnreadable(
                    () -> engines.read(TWO_LINES, Instant.now().minusSeconds(1)),
                    Reason.OUT_OF_TIME,
                    "ran out of time");
        }
    }
}
