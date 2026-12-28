package io.github.jamalakhras.fennas.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Timeout(5)
class ProviderStreamTest {
    private static void send(Lines lines, String text) {
        lines.onNext(List.of(ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"\r", "\n", "\r\n"})
    void recognizesEverySseLineEndingAcrossBufferBoundaries(String separator) throws Exception {
        Lines lines = new Lines(1024);
        for (byte b : ("data: {}" + separator + separator).getBytes(StandardCharsets.UTF_8)) {
            lines.onNext(List.of(ByteBuffer.wrap(new byte[] {b})));
        }
        lines.onComplete();
        try (ProviderStream stream = new ProviderStream(200, null, lines, Duration.ofSeconds(1))) {
            assertThat(stream.nextEvent(Duration.ofSeconds(1))).containsExactly("data: {}");
            assertThat(stream.nextEvent(Duration.ofSeconds(1))).isNull();
        }
    }

    @Test
    void anExpiredAllowanceCannotDrainAlreadyQueuedEvents() {
        Lines lines = new Lines(1024);
        send(lines, "data: {}\n\n");
        try (ProviderStream stream = new ProviderStream(200, null, lines, Duration.ofSeconds(1))) {
            assertThatThrownBy(() -> stream.nextEvent(Duration.ZERO)).isInstanceOf(ProviderUnavailableException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"\r", "\n", "\r\n"})
    void deliversAFinalEventWithoutABlankLine(String separator) throws Exception {
        Lines lines = new Lines(1024);
        send(lines, "data: [DONE]" + separator);
        lines.onComplete();
        try (ProviderStream stream = new ProviderStream(200, null, lines, Duration.ofSeconds(1))) {
            assertThat(stream.nextEvent(Duration.ofSeconds(1))).containsExactly("data: [DONE]");
            assertThat(stream.nextEvent(Duration.ofSeconds(1))).isNull();
        }
    }

    @Test
    void discardsAnUnterminatedLastLineAtEof() throws Exception {
        Lines lines = new Lines(1024);
        send(lines, "data: [DONE]");
        lines.onComplete();
        try (ProviderStream stream = new ProviderStream(200, null, lines, Duration.ofSeconds(1))) {
            assertThat(stream.nextEvent(Duration.ofSeconds(1))).isNull();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void linesCannotRenewTheOverallAllowance(boolean errorBody) throws Exception {
        Lines lines = new Lines(100_000);
        try (var writer = Executors.newSingleThreadScheduledExecutor();
                ProviderStream stream = new ProviderStream(200, null, lines, Duration.ofSeconds(1))) {
            var sending = writer.scheduleAtFixedRate(() -> send(lines, ": still here\n"), 0, 10, TimeUnit.MILLISECONDS);
            assertThatThrownBy(() -> {
                        if (errorBody) {
                            stream.whole(Duration.ofMillis(100));
                        } else {
                            stream.nextEvent(Duration.ofMillis(100));
                        }
                    })
                    .isInstanceOf(ProviderUnavailableException.class);
            assertThat(sending.isDone()).isFalse();
            sending.cancel(true);
            writer.shutdownNow();
        }
    }
}
