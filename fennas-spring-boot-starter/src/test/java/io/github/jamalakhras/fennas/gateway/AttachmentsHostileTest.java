package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class AttachmentsHostileTest extends AttachmentsTestSupport {

    private static final String BUSY = "reader_busy";

    private static String manyImagesBody(int count) {
        StringBuilder parts = new StringBuilder("{\"type\":\"text\",\"text\":\"Look\"}");
        for (int i = 0; i < count; i++) {
            parts.append(",{\"type\":\"image_url\",\"image_url\":{\"url\":\"")
                    .append(IMAGE)
                    .append('i')
                    .append(i)
                    .append("\"}}");
        }
        return "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":[" + parts + "]}]}";
    }

    private static FakeReader.Reading stubbornUntil(AtomicBoolean release) {
        return () -> {
            while (!release.get()) {
                Thread.onSpinWait();
            }
            return FakeReader.NOTHING;
        };
    }

    private static long done(List<Future<Answer>> answers) {
        return answers.stream().filter(Future::isDone).count();
    }

    @Test
    void readsThreeHundredImagesOfOneRequestInOrderInOneTask() throws Exception {
        provider.respond(200, ANSWER);
        List<String> order = new CopyOnWriteArrayList<>();
        Set<String> workers = ConcurrentHashMap.newKeySet();
        FakeReader reader = new FakeReader();
        for (int i = 0; i < 300; i++) {
            String data = "i" + i;
            reader.on(data, () -> {
                order.add(data);
                workers.add(Thread.currentThread().getName());
                return FakeReader.NOTHING;
            });
        }
        try (Gateway gateway = start(reader, 2, Duration.ofSeconds(30))) {
            Answer answer = call(gateway, "a", manyImagesBody(300));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(order)
                    .containsExactlyElementsOf(
                            IntStream.range(0, 300).mapToObj(i -> "i" + i).toList());
            assertThat(workers).hasSize(1);
            assertThat(reader.calls()).isEqualTo(300);
            assertThat(provider.received()).hasSize(1);
        }
    }

    @Test
    void answersExactlyOneRequestBusyWhenThereIsOneTenantMoreThanThereAreReaders() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader()
                .on("t1", FakeReader.until(release))
                .on("t2", FakeReader.until(release))
                .on("t3", FakeReader.until(release));
        try (Gateway gateway = start(reader, 2, Duration.ofSeconds(30))) {
            List<Future<Answer>> answers = List.of(
                    callLater(gateway, "a", imageBody("t1")),
                    callLater(gateway, "b", imageBody("t2")),
                    callLater(gateway, "c", imageBody("t3")));
            await(() -> reader.running() == 2 && done(answers) == 1);

            release.countDown();
            List<Integer> statuses = new ArrayList<>();
            for (Future<Answer> answer : answers) {
                statuses.add(answer.get().status());
            }
            assertThat(statuses).containsExactlyInAnyOrder(200, 200, 503);
            assertThat(reader.calls()).isEqualTo(2);
        }
    }

    @Test
    void keepsAFloodingTenantToHalfTheReadersWhileAnotherTenantIsRead() throws Exception {
        provider.respond(200, ANSWER);
        AtomicBoolean release = new AtomicBoolean();
        FakeReader reader = new FakeReader();
        for (int i = 0; i < 4; i++) {
            reader.on("a" + i, stubbornUntil(release));
        }
        try (Gateway gateway = start(reader, 4, Duration.ofSeconds(30))) {
            try {
                double before = busy("a");
                List<Future<Answer>> flood = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    flood.add(callLater(gateway, "a", imageBody("a" + i)));
                }
                await(() -> reader.running() == 2 && done(flood) == 2);

                for (Future<Answer> answer : flood) {
                    if (answer.isDone()) {
                        assertThat(answer.get().status()).isEqualTo(503);
                        assertThat(answer.get().code()).isEqualTo(BUSY);
                    }
                }
                assertThat(busy("a")).isEqualTo(before + 2);
                for (int i = 0; i < 5; i++) {
                    assertThat(call(gateway, "b", imageBody("b" + i)).status()).isEqualTo(200);
                }
                assertThat(reader.calls()).isEqualTo(7);
                release.set(true);
                List<Integer> statuses = new ArrayList<>();
                for (Future<Answer> answer : flood) {
                    statuses.add(answer.get().status());
                }
                assertThat(statuses).containsExactlyInAnyOrder(200, 200, 503, 503);
            } finally {
                release.set(true);
            }
        }
    }

    @Test
    void answersAtTheLimitForAReaderThatNeverReturnsAndKeepsItCountedAgainstItsTenant() throws Exception {
        provider.respond(200, ANSWER);
        AtomicBoolean release = new AtomicBoolean();
        FakeReader reader = new FakeReader().on("never", stubbornUntil(release));
        try (Gateway gateway = start(reader, 2, Duration.ofSeconds(1))) {
            try {
                long started = System.nanoTime();
                Answer answer = call(gateway, "a", imageBody("never"));

                assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
                assertThat(answer.status()).isEqualTo(500);
                assertThat(answer.code()).isEqualTo("redaction_timeout");
                assertThat(reader.running()).isEqualTo(1);

                assertThat(call(gateway, "a", imageBody("other")).code()).isEqualTo(BUSY);
                assertThat(call(gateway, "b", imageBody("other")).status()).isEqualTo(200);
            } finally {
                release.set(true);
            }
            await(() -> reader.running() == 0);
            assertThat(callWhenFree(gateway, "a", imageBody("other")).status()).isEqualTo(200);
        }
    }
}
