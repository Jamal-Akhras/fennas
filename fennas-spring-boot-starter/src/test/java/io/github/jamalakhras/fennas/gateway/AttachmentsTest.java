package io.github.jamalakhras.fennas.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.audit.Redactions;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException;
import io.github.jamalakhras.fennas.core.redact.UnreadableAttachmentException.Reason;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.testsupport.FakeProvider;
import io.micrometer.tracing.Tracer;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class AttachmentsTest extends AttachmentsTestSupport {

    private static final String JANE = "jane@example.com";
    private static final String SECRET = "sk-proj-" + "a1B2".repeat(12);

    private static String pdfBody(String data) {
        return "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Look\"},{\"type\":\"file\",\"file\":{\"file_data\":"
                + "\"data:application/pdf;base64," + data + "\"}}]}]}";
    }

    private static String twoImagesBody(String first, String second) {
        return "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"Look\"},{\"type\":\"image_url\",\"image_url\":{\"url\":\"" + IMAGE
                + first + "\"}},{\"type\":\"image_url\",\"image_url\":{\"url\":\"" + IMAGE + second + "\"}}]}]}";
    }

    @Test
    void refusesAnImageHoldingASecretNamingThePart() throws Exception {
        FakeReader reader = new FakeReader().on("one", FakeReader.text("Key", SECRET));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.code()).isEqualTo("policy_denied");
            assertThat(answer.message())
                    .isEqualTo("This request contains a secret such as an API key or private key in the image at '"
                            + PATH + "', which this policy refuses" + FOR_CLASS);
            assertThat(provider.received()).isEmpty();
            Intent intent = intentOf(answer);
            assertThat(intent.allowed()).isFalse();
            assertThat(intent.redactions()).isNull();
        }
    }

    @Test
    void coverImagesDoesNotChangeSecretRefusal() throws Exception {
        FakeReader reader = new FakeReader().on("one", FakeReader.text("Key", SECRET));
        try (Gateway gateway = startWithCoverImages(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.code()).isEqualTo("policy_denied");
            assertThat(answer.message()).contains("contains a secret").doesNotContain(SECRET);
            assertThat(reader.covered()).isZero();
            assertThat(provider.received()).isEmpty();
        }
    }

    @Test
    void refusesASecretInAPdfAsARefusedValue() throws Exception {
        FakeReader reader = new FakeReader().on("doc", FakeReader.text("Key", SECRET));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", pdfBody("doc"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message())
                    .isEqualTo("This request contains a secret such as an API key or private key in the PDF at '" + PATH
                            + "', which this policy refuses" + FOR_CLASS)
                    .doesNotContain(SECRET);
            assertThat(provider.received()).isEmpty();
        }
    }

    @Test
    void sendsOnlyTheReplacedBytesOfAnOpenAiFile() throws Exception {
        FakeReader reader = new FakeReader().on("original", FakeReader.text(JANE));
        provider.respond(200, ANSWER);
        String body = """
                {"model":"qwen3","messages":[{"role":"user","content":[
                  {"type":"file","file":{"file_data":"data:image/png;base64,original","filename":"cover.png"}}]}]}""";
        try (Gateway gateway = startWithCoverImages(reader)) {
            assertThat(call(gateway, "a", body).status()).isEqualTo(200);
            assertThat(provider.received()).hasSize(1);
            assertThat(provider.received().getFirst().body())
                    .contains("\"file_data\":\"data:image/png;base64,covered:original\"", "\"filename\":\"cover.png\"")
                    .doesNotContain("base64,original");
        }
    }

    @Test
    void refusesAnOpenAiFileWithConflictingAttachmentFields() throws Exception {
        FakeReader reader = new FakeReader().on("original", FakeReader.text(JANE));
        String body = """
                {"model":"qwen3","messages":[{"role":"user","content":[
                  {"type":"file","file":{"file_data":"data:image/png;base64,original"},
                   "image_url":{"url":"data:image/png;base64,other"}}]}]}""";
        try (Gateway gateway = startWithCoverImages(reader)) {
            Answer answer = call(gateway, "a", body);
            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message()).contains("fields that conflict with its type");
            assertThat(reader.calls()).isZero();
            assertThat(provider.received()).isEmpty();
        }
    }

    @Test
    void sendsOnlyTheReplacedBytesOfANestedAnthropicImage() throws Exception {
        FakeReader reader = new FakeReader().on("original", FakeReader.text(JANE));
        provider.respond(200, """
                {"id":"m","type":"message","role":"assistant","content":[{"type":"text","text":"Hi"}],
                 "usage":{"input_tokens":5,"output_tokens":1}}""");
        try (Gateway gateway = startWithCoverImages(reader)) {
            Answer answer = call(gateway, "a", anthropicImage(""), name -> null, WireFormat.ANTHROPIC);
            assertThat(answer.status()).isEqualTo(200);
            assertThat(provider.received()).hasSize(1);
            assertThat(provider.received().getFirst().body())
                    .contains("\"data\":\"covered:original\"")
                    .doesNotContain("\"data\":\"original\"");
        }
    }

    @Test
    void refusesANestedAnthropicImageWithConflictingFields() throws Exception {
        FakeReader reader = new FakeReader().on("original", FakeReader.text(JANE));
        String extra = ",\"image_url\":{\"url\":\"data:image/png;base64,other\"}";
        try (Gateway gateway = startWithCoverImages(reader)) {
            Answer answer = call(gateway, "a", anthropicImage(extra), name -> null, WireFormat.ANTHROPIC);
            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message()).contains("fields that conflict with its type");
            assertThat(reader.calls()).isZero();
            assertThat(provider.received()).isEmpty();
        }
    }

    private static String anthropicImage(String extra) {
        return """
                {"model":"claude","max_tokens":32,"messages":[{"role":"user","content":[
                  {"type":"tool_result","tool_use_id":"tool-1","content":[
                    {"type":"image","source":{"type":"base64","media_type":"image/png","data":"original"}%s}]}]}]}""".formatted(extra);
    }

    @Test
    void anExplicitUnreadAttachmentsPolicyStillForwardsAPdfWithoutReading() throws Exception {
        FakeReader reader = new FakeReader();
        provider.respond(200, ANSWER);
        try (Gateway gateway = start(reader)) {
            assertThat(call(gateway, "lax", pdfBody("AAAA")).status()).isEqualTo(200);
            assertThat(reader.calls()).isZero();
            assertThat(provider.received()).hasSize(1);
            assertThat(provider.received().getFirst().body()).contains("data:application/pdf;base64,AAAA");
        }
    }

    @Test
    void coverImagesDoesNotEnablePdfRewriting() throws Exception {
        FakeReader reader = new FakeReader().on("doc", FakeReader.text(JANE));
        try (Gateway gateway = startWithCoverImages(reader)) {
            Answer answer = call(gateway, "a", pdfBody("doc"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.code()).isEqualTo("policy_denied");
            assertThat(answer.message())
                    .isEqualTo("This request contains an email address in the PDF at '" + PATH
                            + "', where Fennas cannot replace it, so this policy refuses it" + FOR_CLASS)
                    .doesNotContain(JANE);
            assertThat(reader.covered()).isZero();
            assertThat(provider.received()).isEmpty();
        }
    }

    @Test
    void sendsAnImageWithNothingFoundAsItCame() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text("Hello", "world"));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(provider.received().getFirst().body()).contains("\"url\":\"" + IMAGE + "one\"");
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void refusesAnImageWithADetectedRedactionWhenCoverImagesIsNotEnabled() throws Exception {
        FakeReader reader = readerWithAnEmail();
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.code()).isEqualTo("policy_denied");
            assertThat(answer.message())
                    .isEqualTo(
                            "Fennas found a value to redact in an image, but 'cover-images' is not enabled for this data class");
            assertThat(reader.calls()).isEqualTo(1);
            assertThat(reader.covered()).isZero();
            assertThat(provider.received()).isEmpty();
        }
    }

    @Test
    void coversAnImageOnlyWhenThePolicyOptsIn() throws Exception {
        provider.respond(200, ANSWER_WITH_EMAIL);
        FakeReader reader = readerWithAnEmail();
        try (Gateway gateway = startWithCoverImages(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(answer.message()).contains("Write to jane@example.com");
            assertThat(reader.calls()).isEqualTo(1);
            assertThat(reader.covered()).isEqualTo(1);
            assertThat(provider.received().getFirst().body())
                    .contains("covered:one")
                    .doesNotContain(JANE);
        }
    }

    @Test
    void ordinaryTextRedactionDoesNotNeedCoverImages() throws Exception {
        provider.respond(200, ANSWER_WITH_EMAIL);
        FakeReader reader = readerWithAnEmail();
        String body = "{\"model\":\"qwen3\",\"messages\":[{\"role\":\"user\",\"content\":\"Write to " + JANE + "\"}]}";
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", body);

            assertThat(answer.status()).isEqualTo(200);
            assertThat(answer.message()).contains("Write to jane@example.com");
            assertThat(provider.received().getFirst().body())
                    .contains("[EMAIL_1]")
                    .doesNotContain(JANE);
            assertThat(reader.calls()).isZero();
        }
    }

    @Test
    void sendsFilesUnreadWhenThePolicyAllowsIt() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text(JANE));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "lax", imageBody("one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(provider.received().getFirst().body()).contains(IMAGE + "one");
            assertThat(reader.calls()).isZero();
        }
    }

    @Test
    void readsNothingWhenThePolicyHasNoDetectors() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text(JANE));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "plain", imageBody("one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(reader.calls()).isZero();
        }
    }

    @Test
    void refusesFilesWhenNoReaderIsInstalled() throws Exception {
        try (Gateway gateway = TestGateway.start(config(), ENVIRONMENT::get, http, Clock.systemUTC())) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message())
                    .isEqualTo("This gateway cannot read the image at '" + PATH
                            + "' because the fennas-attachments module is not installed, so this policy refuses it"
                            + FOR_CLASS + ". Add the module, or allow 'unread-attachments' for that class");
            assertThat(provider.received()).isEmpty();
        }
    }

    @Test
    void refusesAnUnreadableFileWithoutEchoingTheReaderException() throws Exception {
        FakeReader reader = new FakeReader().on("one", () -> {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "cannot read " + SECRET);
        });
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message())
                    .isEqualTo("Fennas cannot read the image at '" + PATH + "', so this policy refuses it" + FOR_CLASS);
            assertThat(intentOf(answer).toString()).doesNotContain(SECRET, "a1B2");
        }
    }

    @Test
    void refusesAFileOverACapWith413() throws Exception {
        FakeReader reader = new FakeReader().on("one", () -> {
            throw new UnreadableAttachmentException(Reason.TOO_LARGE, "oversized " + SECRET);
        });
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(413);
            assertThat(answer.code()).isEqualTo("request_too_large");
            assertThat(answer.message()).isEqualTo("The image at '" + PATH + "' exceeds the attachment size limits");
            assertThat(intentOf(answer).toString()).doesNotContain(SECRET, "a1B2");
        }
    }

    @Test
    void refusesWhenReadingPassesItsTimeLimit() throws Exception {
        FakeReader reader = new FakeReader().on("slow", FakeReader.after(Duration.ofSeconds(5)));
        try (Gateway gateway = start(reader, 4, Duration.ofSeconds(1))) {
            long started = System.nanoTime();
            Answer answer = call(gateway, "a", imageBody("slow"));

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            assertThat(answer.status()).isEqualTo(500);
            assertThat(answer.code()).isEqualTo("redaction_timeout");
            assertThat(answer.message())
                    .isEqualTo("Fennas could not finish reading the image at '" + PATH
                            + "' within 1s, so it was not sent");
            await(reader::interrupted);
        }
    }

    @Test
    void answersBusyWhenEveryReaderIsTaken() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("held", FakeReader.until(release));
        try (Gateway gateway = start(reader, 1, Duration.ofSeconds(30))) {
            Future<Answer> first = callLater(gateway, "a", imageBody("held"));
            await(() -> reader.running() == 1);
            double before = busy("b");

            Answer second = call(gateway, "b", imageBody("other"));

            assertThat(second.status()).isEqualTo(503);
            assertThat(second.code()).isEqualTo("reader_busy");
            assertThat(second.message())
                    .isEqualTo("Fennas is reading as many images and PDFs as it can at once; try again shortly");
            assertThat(busy("b")).isEqualTo(before + 1);
            assertThat(GatewayTestSupport.auditRecordsIn(directory.resolve("audit"), second.trace()))
                    .isEmpty();

            release.countDown();
            assertThat(first.get().status()).isEqualTo(200);
            assertThat(callWhenFree(gateway, "b", imageBody("other")).status()).isEqualTo(200);
        }
    }

    @Test
    void readsAFileOnceAcrossTurnsOfOneTenant() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text("Hello"));
        try (Gateway gateway = start(reader)) {
            assertThat(call(gateway, "a", imageBody("one")).status()).isEqualTo(200);
            assertThat(call(gateway, "a", imageBody("one")).status()).isEqualTo(200);
            assertThat(reader.calls()).isEqualTo(1);

            assertThat(call(gateway, "b", imageBody("one")).status()).isEqualTo(200);
            assertThat(reader.calls()).isEqualTo(2);
        }
    }

    private static AttachmentText laterCandidate() {
        return FakeReader.text(List.of(List.of("Key ", "x"), List.of("Key ", SECRET)), "Key", "x");
    }

    @Test
    void cachesEveryCandidate() throws Exception {
        FakeReader reader = new FakeReader().on("one", laterCandidate());
        try (Gateway gateway = start(reader)) {
            Answer first = call(gateway, "a", imageBody("one"));
            Answer second = call(gateway, "a", imageBody("one"));

            assertThat(first.status()).isEqualTo(403);
            assertThat(second.message()).isEqualTo(first.message());
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void refusesAValueFoundOnlyInALaterCandidate() throws Exception {
        FakeReader reader = new FakeReader().on("one", laterCandidate());
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message()).startsWith("This request contains a secret such as an API key");
        }
    }

    @Test
    void startsTheScanTimeLimitAfterReading() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("slow", FakeReader.after(Duration.ofSeconds(1)));
        try (Gateway gateway = FennasAutoConfiguration.start(
                ConfigFile.read(config()),
                ENVIRONMENT::get,
                new ProviderClient(http, 1_024 * 1_024),
                Clock.systemUTC(),
                1_000_000,
                Duration.ofMinutes(1),
                Duration.ofMillis(200),
                Tracer.NOOP,
                new AttachmentReading(reader, 4, Duration.ofSeconds(30)))) {
            call(gateway, "a", imageBody("warm-up"));
            call(gateway, "a", imageBody("warm-up"));
            Answer answer = call(gateway, "a", imageBody("slow"));

            assertThat(answer.status()).isEqualTo(200);
        }
    }

    @Test
    void refusesAStackOverflowFromAReaderAsUnreadable() throws Exception {
        FakeReader reader = new FakeReader().on("one", () -> {
            throw new StackOverflowError("secret text " + JANE);
        });
        Logger logger = (Logger) LoggerFactory.getLogger(AttachmentReading.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message())
                    .isEqualTo("Fennas cannot read the image at '" + PATH + "', so this policy refuses it" + FOR_CLASS);
            assertThat(appender.list)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .containsExactly("Reading an image or PDF failed with java.lang.StackOverflowError");
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    void refusesAFileInADryRunAsARealCallWould() throws Exception {
        FakeReader reader = new FakeReader().on("one", FakeReader.text(SECRET));
        try (Gateway gateway = start(reader)) {
            Answer answer =
                    call(gateway, "a", imageBody("one"), name -> Gateway.DRY_RUN_HEADER.equals(name) ? "true" : null);

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.message()).startsWith("This request contains a secret such as an API key");
        }
    }

    @Test
    void readsOnceWhenTheRequestFallsBack() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader().on("one", FakeReader.text("Hello"));
        try (Gateway gateway = start(reader)) {
            Answer answer = call(gateway, "a", imageBody("fell", "one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(provider.received()).hasSize(1);
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void answersAtTheLimitWhileTheReaderFinishesItsCall() throws Exception {
        FakeReader reader = new FakeReader()
                .on("one", FakeReader.stubbornFor(Duration.ofSeconds(3)))
                .on("two", FakeReader.stubbornFor(Duration.ofSeconds(3)));
        try (Gateway gateway = start(reader, 2, Duration.ofSeconds(1))) {
            long started = System.nanoTime();
            Answer answer = call(gateway, "a", twoImagesBody("one", "two"));
            Duration took = Duration.ofNanos(System.nanoTime() - started);

            assertThat(took).isLessThan(Duration.ofMillis(1_500));
            assertThat(answer.status()).isEqualTo(500);
            assertThat(answer.code()).isEqualTo("redaction_timeout");
            assertThat(answer.message()).contains("the image at '" + PATH + "' within 1s");
            assertThat(reader.running()).isEqualTo(1);

            await(() -> reader.running() == 0);
            Thread.sleep(300);
            assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThan(Duration.ofMillis(2_900));
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void stopsBetweenFilesAfterTheLimit() throws Exception {
        FakeReader reader = new FakeReader()
                .on("one", FakeReader.stubbornFor(Duration.ofMillis(1_500)))
                .on("two", FakeReader.stubbornFor(Duration.ofMillis(1_500)));
        try (Gateway gateway = start(reader, 2, Duration.ofSeconds(1))) {
            Answer answer = call(gateway, "a", twoImagesBody("one", "two"));

            assertThat(answer.status()).isEqualTo(500);
            await(() -> reader.running() == 0);
            Thread.sleep(300);
            assertThat(reader.calls()).isEqualTo(1);
        }
    }

    @Test
    void letsOneTenantHoldHalfTheReaders() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("a1", FakeReader.until(release)).on("a2", FakeReader.until(release));
        try (Gateway gateway = start(reader, 4, Duration.ofSeconds(30))) {
            Future<Answer> first = callLater(gateway, "a", imageBody("a1"));
            Future<Answer> second = callLater(gateway, "a", imageBody("a2"));
            await(() -> reader.running() == 2);
            double before = busy("a");

            Answer third = call(gateway, "a", imageBody("a3"));
            Answer other = call(gateway, "b", imageBody("b1"));

            assertThat(third.status()).isEqualTo(503);
            assertThat(third.code()).isEqualTo("reader_busy");
            assertThat(third.message())
                    .isEqualTo("Fennas is reading as many images and PDFs as it can at once; try again shortly");
            assertThat(busy("a")).isEqualTo(before + 1);
            assertThat(other.status()).isEqualTo(200);

            release.countDown();
            assertThat(first.get().status()).isEqualTo(200);
            assertThat(second.get().status()).isEqualTo(200);
        }
    }

    @Test
    void countsAnAbandonedReadAgainstItsTenant() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader()
                .on("s1", FakeReader.stubbornFor(Duration.ofSeconds(3)))
                .on("s2", FakeReader.stubbornFor(Duration.ofSeconds(3)));
        try (Gateway gateway = start(reader, 4, Duration.ofSeconds(1))) {
            Future<Answer> first = callLater(gateway, "a", imageBody("s1"));
            Future<Answer> second = callLater(gateway, "a", imageBody("s2"));
            assertThat(first.get().status()).isEqualTo(500);
            assertThat(second.get().status()).isEqualTo(500);

            assertThat(call(gateway, "a", imageBody("a3")).status()).isEqualTo(503);

            await(() -> reader.running() == 0);
            assertThat(callWhenFree(gateway, "a", imageBody("a3")).status()).isEqualTo(200);
        }
    }

    @Test
    void bindsOneReaderWhenThereIsOne() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("a1", FakeReader.until(release));
        try (Gateway gateway = start(reader, 1, Duration.ofSeconds(30))) {
            Future<Answer> held = callLater(gateway, "a", imageBody("a1"));
            await(() -> reader.running() == 1);

            assertThat(call(gateway, "a", imageBody("a2")).code()).isEqualTo("reader_busy");
            assertThat(call(gateway, "b", imageBody("b1")).code()).isEqualTo("reader_busy");

            release.countDown();
            held.get();
        }
    }

    @Test
    void boundsNothingWhenEverythingIsCached() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("a1", FakeReader.until(release)).on("a2", FakeReader.until(release));
        try (Gateway gateway = start(reader, 4, Duration.ofSeconds(30))) {
            assertThat(call(gateway, "a", imageBody("cached")).status()).isEqualTo(200);
            Future<Answer> first = callLater(gateway, "a", imageBody("a1"));
            Future<Answer> second = callLater(gateway, "a", imageBody("a2"));
            await(() -> reader.running() == 2);

            assertThat(call(gateway, "a", imageBody("cached")).status()).isEqualTo(200);
            assertThat(reader.calls()).isEqualTo(3);

            release.countDown();
            first.get();
            second.get();
        }
    }

    @Test
    void releasesTheTenantWhenThePoolRejects() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = new FakeReader().on("b1", FakeReader.until(release)).on("c1", FakeReader.until(release));
        try (Gateway gateway = start(reader, 2, Duration.ofSeconds(30))) {
            Future<Answer> fromB = callLater(gateway, "b", imageBody("b1"));
            Future<Answer> fromC = callLater(gateway, "c", imageBody("c1"));
            await(() -> reader.running() == 2);

            assertThat(call(gateway, "a", imageBody("a1")).code()).isEqualTo("reader_busy");

            release.countDown();
            fromB.get();
            fromC.get();
            await(() -> reader.running() == 0);
            assertThat(callWhenFree(gateway, "a", imageBody("a1")).status()).isEqualTo(200);
        }
    }

    private static final class StuckPool extends ThreadPoolExecutor {

        private volatile boolean stuck = true;

        StuckPool() {
            super(4, 4, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
        }

        @Override
        public void execute(Runnable task) {
            if (!stuck) {
                super.execute(task);
            }
        }
    }

    @Test
    void givesTheTenantItsReaderBackWhenAJobIsCancelledBeforeItStarts() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader();
        StuckPool pool = new StuckPool();
        try (AttachmentReading reading = new AttachmentReading(reader, 4, Duration.ofMillis(200), pool);
                Gateway gateway = TestGateway.start(config(), ENVIRONMENT::get, http, Clock.systemUTC(), reading)) {
            for (int i = 0; i < 3; i++) {
                Answer answer = call(gateway, "a", imageBody("stuck" + i));
                assertThat(answer.code()).isEqualTo("redaction_timeout");
            }
            pool.stuck = false;

            assertThat(call(gateway, "a", imageBody("first")).status()).isEqualTo(200);
            assertThat(call(gateway, "a", imageBody("second")).status()).isEqualTo(200);
            assertThat(call(gateway, "a", imageBody("third")).status()).isEqualTo(200);
            assertThat(reader.calls()).isEqualTo(3);
        }
    }

    private static final String ANSWER_WITH_EMAIL = "{\"id\":\"c\",\"model\":\"qwen3:32b\",\"choices\":[{\"index\":0,"
            + "\"message\":{\"role\":\"assistant\",\"content\":\"Write to [EMAIL_1]\"}}],"
            + "\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":1}}";

    private static FakeReader readerWithAnEmail() {
        return new FakeReader().on("one", FakeReader.text("Write", JANE));
    }

    @Test
    void sendsTheCoveredImageAndRestoresTheAnswer() throws Exception {
        provider.respond(200, ANSWER_WITH_EMAIL);
        try (Gateway gateway = startWithCoverImages(readerWithAnEmail())) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(200);
            assertThat(answer.message()).contains("Write to jane@example.com");
            String sent = provider.received().getFirst().body();
            assertThat(sent).contains("\"url\":\"" + IMAGE + "covered:one\"").doesNotContain(IMAGE + "one");
            AuditKeys keys = AuditKeys.of(AUDIT_KEYS.publicKey(), AUDIT_KEYS.signingKey(), AUDIT_KEYS.hmacKey());
            assertThat(intentOf(answer).redactions())
                    .isEqualTo(new Redactions(Map.of("email", 1), keys.hmac(sent.getBytes(StandardCharsets.UTF_8))));
        }
    }

    @Test
    void coversRightAfterReadingOnOneReaderWithoutAnsweringBusy() throws Exception {
        provider.respond(200, ANSWER_WITH_EMAIL);
        FakeReader reader = new FakeReader();
        for (int i = 0; i < 200; i++) {
            reader.on("shot" + i, FakeReader.text("Write", JANE));
        }
        try (Gateway gateway = startWithCoverImages(reader, 1, Duration.ofSeconds(30))) {
            for (int i = 0; i < 200; i++) {
                assertThat(call(gateway, "a", imageBody("shot" + i)).status()).isEqualTo(200);
            }
            assertThat(reader.covered()).isEqualTo(200);
        }
    }

    @Test
    void restoresAPlaceholderFromAnImageInAStream() throws Exception {
        provider.respond(200, """
                data: {"id":"c","model":"qwen3:32b","choices":[{"index":0,"delta":{"content":"Write to [EMA"}}]}

                data: {"id":"c","model":"qwen3:32b","choices":[{"index":0,"delta":{"content":"IL_1] now"},"finish_reason":"stop"}]}

                data: [DONE]

                """);
        StringBuilder events = new StringBuilder();
        StreamTarget target = new StreamTarget() {
            @Override
            public void open(Map<String, String> headers) {}

            @Override
            public void write(byte[] event) {
                events.append(new String(event, StandardCharsets.UTF_8));
            }
        };
        String body = imageBody("one").replace("\"model\":\"qwen3\",", "\"model\":\"qwen3\",\"stream\":true,");
        try (Gateway gateway = startWithCoverImages(readerWithAnEmail())) {
            Optional<Gateway.Result> result = gateway.complete(
                    "trace-stream",
                    WireFormat.OPENAI,
                    Optional.of(Objects.requireNonNull(KEYS.get("a")).value()),
                    new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                    name -> null,
                    target);

            assertThat(result).isEmpty();
            assertThat(provider.received().getFirst().body()).contains(IMAGE + "covered:one");
            assertThat(events.toString())
                    .contains("jane@example.com")
                    .doesNotContain("[EMA")
                    .doesNotContain("EMAIL_1");
        }
    }

    @Test
    void refusesWhenCoveringMakesTheRequestTooLarge() throws Exception {
        int room = 1_000_000 - imageBody("").length();
        String data = "x".repeat(room);
        FakeReader reader = new FakeReader().on(data, FakeReader.text("Write", JANE));
        try (Gateway gateway = startWithCoverImages(reader)) {
            Answer answer = call(gateway, "a", imageBody(data));

            assertThat(answer.status()).isEqualTo(413);
            assertThat(answer.code()).isEqualTo("request_too_large");
            assertThat(answer.message())
                    .isEqualTo("Covering the values in the image at '" + PATH + "' makes the request 1000008 bytes,"
                            + " more than the limit of 1000000");
            assertThat(provider.received()).isEmpty();
        }
    }

    @Test
    void refusesWhenCoveringPassesTheTimeLimit() throws Exception {
        FakeReader reader = readerWithAnEmail()
                .on("slow", FakeReader.text("Write", JANE))
                .coveringOn("slow", FakeReader.after(Duration.ofSeconds(5)));
        try (Gateway gateway = startWithCoverImages(reader, 4, Duration.ofSeconds(1))) {
            long started = System.nanoTime();
            Answer answer = call(gateway, "a", imageBody("slow"));

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
            assertThat(answer.status()).isEqualTo(500);
            assertThat(answer.code()).isEqualTo("redaction_timeout");
            assertThat(answer.message())
                    .isEqualTo("Fennas could not finish reading the image at '" + PATH
                            + "' within 1s, so it was not sent");
            assertThat(provider.received()).isEmpty();
            await(reader::interrupted);
        }
    }

    @Test
    void answersBusyWhenNoReaderIsFreeToCover() throws Exception {
        provider.respond(200, ANSWER);
        CountDownLatch release = new CountDownLatch(1);
        FakeReader reader = readerWithAnEmail()
                .on("h1", FakeReader.text("Write", JANE))
                .on("h2", FakeReader.text("Write", JANE))
                .coveringOn("h1", FakeReader.until(release))
                .coveringOn("h2", FakeReader.until(release));
        try (Gateway gateway = startWithCoverImages(reader, 2, Duration.ofSeconds(30))) {
            assertThat(call(gateway, "b", imageBody("one")).status()).isEqualTo(200);
            Future<Answer> first = callLater(gateway, "a", imageBody("h1"));
            Future<Answer> second = callLater(gateway, "c", imageBody("h2"));
            await(() -> reader.covered() == 3 && reader.running() == 2);
            double before = busy("b");

            Answer answer = call(gateway, "b", imageBody("one"));

            assertThat(answer.status()).isEqualTo(503);
            assertThat(answer.code()).isEqualTo("reader_busy");
            assertThat(answer.message())
                    .isEqualTo("Fennas is reading as many images and PDFs as it can at once; try again shortly");
            assertThat(busy("b")).isEqualTo(before + 1);
            assertThat(provider.received()).hasSize(1);

            release.countDown();
            assertThat(first.get().status()).isEqualTo(200);
            assertThat(second.get().status()).isEqualTo(200);
        }
    }

    @Test
    void sendsTheSameBytesOnTheNextTurn() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = readerWithAnEmail();
        String first = imageBody("one");
        String second = first.substring(0, first.length() - 2) + ",{\"role\":\"assistant\",\"content\":\"Hi\"}]}";
        try (Gateway gateway = startWithCoverImages(reader)) {
            assertThat(call(gateway, "a", first).status()).isEqualTo(200);
            assertThat(call(gateway, "a", second).status()).isEqualTo(200);

            assertThat(reader.calls()).isEqualTo(1);
            assertThat(reader.covered()).isEqualTo(2);
            assertThat(provider.received()).hasSize(2);
            for (FakeProvider.Received received : provider.received()) {
                assertThat(received.body()).contains("\"url\":\"" + IMAGE + "covered:one\"");
            }
        }
    }

    @Test
    void refusesAndSendsNothingWhenCoveringFails() throws Exception {
        FakeReader reader = readerWithAnEmail().coveringOn("one", () -> {
            throw new UnreadableAttachmentException(Reason.UNREADABLE, "could not cover " + SECRET);
        });
        try (Gateway gateway = startWithCoverImages(reader)) {
            Answer answer = call(gateway, "a", imageBody("one"));

            assertThat(answer.status()).isEqualTo(403);
            assertThat(answer.code()).isEqualTo("policy_denied");
            assertThat(answer.message())
                    .isEqualTo("Fennas cannot read the image at '" + PATH + "', so this policy refuses it" + FOR_CLASS);
            assertThat(intentOf(answer).toString()).doesNotContain(SECRET, "a1B2");
            assertThat(provider.received()).isEmpty();
        }
    }

    private static String[] manyWords(int count) {
        String[] words = new String[count];
        Arrays.fill(words, "word");
        return words;
    }

    @Test
    void readsAgainAReadingOfMoreThanFiftyThousandWords() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader()
                .on("big", FakeReader.text(manyWords(50_001)))
                .on("limit", FakeReader.text(manyWords(50_000)));
        try (Gateway gateway = start(reader)) {
            call(gateway, "a", imageBody("big"));
            call(gateway, "a", imageBody("big"));
            assertThat(reader.calls()).isEqualTo(2);

            call(gateway, "a", imageBody("limit"));
            call(gateway, "a", imageBody("limit"));
            assertThat(reader.calls()).isEqualTo(3);
        }
    }

    @Test
    void evictsTheOldestReadingsWhenTheCacheHoldsMoreThanHalfAMillionWords() throws Exception {
        provider.respond(200, ANSWER);
        FakeReader reader = new FakeReader();
        for (int i = 0; i <= 10; i++) {
            reader.on("file" + i, FakeReader.text(manyWords(50_000)));
        }
        try (Gateway gateway = start(reader)) {
            for (int i = 0; i <= 10; i++) {
                assertThat(call(gateway, "a", imageBody("file" + i)).status()).isEqualTo(200);
            }
            assertThat(reader.calls()).isEqualTo(11);

            call(gateway, "a", imageBody("file10"));
            assertThat(reader.calls()).isEqualTo(11);

            call(gateway, "a", imageBody("file0"));
            assertThat(reader.calls()).isEqualTo(12);
        }
    }
}
