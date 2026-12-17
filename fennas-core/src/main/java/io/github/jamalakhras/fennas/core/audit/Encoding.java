package io.github.jamalakhras.fennas.core.audit;

import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.core.money.Usage;
import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.core.policy.GuardStep;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

final class Encoding {

    static final int VERSION = 1;
    static final int REDACTED_VERSION = 2;
    static final int MONITORED_VERSION = 3;
    static final int USER_VERSION = 4;

    private static final int INTENT = 1;
    private static final int OUTCOME = 2;
    private static final int SEAL = 3;
    private static final int ATTEMPT = 4;
    private static final int CHARGE_ADJUSTMENT = 5;

    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream(512);

    private Encoding() {}

    static byte[] of(AuditEntry entry) {
        Encoding encoding = new Encoding();
        switch (entry) {
            case Intent intent -> encoding.intent(intent);
            case Outcome outcome -> encoding.outcome(outcome);
            case AttemptEvent event -> encoding.attempt(event);
            case ChargeAdjustment adjustment -> encoding.chargeAdjustment(adjustment);
            case Seal seal -> encoding.seal(seal);
        }
        return encoding.bytes.toByteArray();
    }

    private void intent(Intent intent) {
        Redactions redactions = intent.redactions();
        String user = intent.user();
        boolean modes = user != null || intent.monitored();
        int version = VERSION;
        if (user != null) {
            version = USER_VERSION;
        } else if (modes) {
            version = MONITORED_VERSION;
        } else if (redactions != null) {
            version = REDACTED_VERSION;
        }
        header(version, INTENT);
        text(intent.id());
        instant(intent.time());
        text(intent.tenant());
        text(intent.key());
        text(intent.endpoint().configName());
        text(intent.model());
        text(intent.provider());
        text(intent.upstream());
        optionalText(intent.dataClass());
        sha256(intent.configVersion());
        sha256(intent.requestHmac());
        u32(intent.steps().size());
        for (GuardStep step : intent.steps()) {
            text(step.guard());
            if (modes) {
                bytes.write(step.monitored() ? 1 : 0);
            }
            decision(step.decision());
            i64(step.duration().toNanos());
        }
        decision(intent.decision());
        Money reservation = intent.reservation();
        present(reservation != null);
        if (reservation != null) {
            money(reservation);
        }
        if (modes) {
            present(redactions != null);
        }
        if (redactions != null) {
            u32(redactions.values().size());
            redactions.values().forEach((detector, count) -> {
                text(detector);
                u32(count);
            });
            sha256(redactions.sentHmac());
        }
        if (user != null) {
            sha256(user);
        }
    }

    private void outcome(Outcome outcome) {
        header(VERSION, OUTCOME);
        text(outcome.id());
        instant(outcome.time());
        text(outcome.result().code());
        Integer status = outcome.status();
        present(status != null);
        if (status != null) {
            u32(status);
        }
        Usage usage = outcome.usage();
        present(usage != null);
        if (usage != null) {
            i64(usage.inputTokens());
            i64(usage.outputTokens());
            i64(usage.cacheReadTokens());
            i64(usage.cacheWriteTokens());
        }
        money(outcome.cost());
        i64(outcome.duration().toNanos());
        String responseHmac = outcome.responseHmac();
        present(responseHmac != null);
        if (responseHmac != null) {
            sha256(responseHmac);
        }
    }

    private void seal(Seal seal) {
        header(VERSION, SEAL);
        i64(seal.batch());
        u32(seal.records());
        instant(seal.time());
        sha256(seal.previous());
        sha256(seal.root());
        text(seal.key());
        text(seal.hmacKey());
    }

    private void attempt(AttemptEvent event) {
        header(AttemptEvent.VERSION, ATTEMPT);
        Attempt attempt = event.attempt();
        AttemptEvidence evidence = event.evidence();
        UUID request = attempt.requestId();
        LocalDate window = evidence.window();
        var period = evidence.period();
        text(attempt.traceId());
        instant(event.time());
        text(attempt.tenant());
        optionalText(request == null ? null : request.toString());
        text(attempt.endpoint());
        present(attempt.dryRun());
        u32(event.sequence());
        text(evidence.admission().name());
        text(evidence.dispatch().name());
        text(evidence.result().name());
        text(evidence.accounting().name());
        optionalText(evidence.failure());
        optionalMoney(evidence.estimate());
        optionalMoney(evidence.reserved());
        optionalMoney(evidence.released());
        optionalMoney(evidence.charge());
        optionalText(window == null ? null : window.toString());
        optionalText(period == null ? null : period.name());
        optionalText(event.requestCommitment());
        optionalText(event.claimCommitment());
        optionalText(event.intentHash());
        optionalText(event.outcomeHash());
    }

    private void chargeAdjustment(ChargeAdjustment adjustment) {
        header(ChargeAdjustment.VERSION, CHARGE_ADJUSTMENT);
        text(adjustment.id());
        instant(adjustment.timestamp());
        text(adjustment.tenant());
        text(adjustment.adjustmentId().toString());
        instant(adjustment.settledAt());
        money(adjustment.expectedCurrent());
        money(adjustment.correctedTotal());
        sha256(adjustment.originalOutcomeHash());
        optionalText(adjustment.previousAdjustmentHash());
        text(adjustment.reason().name());
    }

    private void optionalMoney(@Nullable Money value) {
        present(value != null);
        if (value != null) {
            money(value);
        }
    }

    private void header(int version, int type) {
        bytes.write(version);
        bytes.write(type);
    }

    private void decision(Decision decision) {
        switch (decision) {
            case Decision.Allow allow -> bytes.write(0);
            case Decision.Deny deny -> {
                bytes.write(1);
                text(deny.refusal().code());
                text(deny.message());
            }
        }
    }

    private void money(Money money) {
        text(money.currency().getCurrencyCode());
        i64(money.nanos());
    }

    private void instant(Instant instant) {
        i64(instant.getEpochSecond());
        u32(instant.getNano());
    }

    private void optionalText(@Nullable String text) {
        present(text != null);
        if (text != null) {
            text(text);
        }
    }

    private void present(boolean present) {
        bytes.write(present ? 1 : 0);
    }

    private void text(String text) {
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        u32(utf8.length);
        bytes.writeBytes(utf8);
    }

    private void sha256(String hex) {
        bytes.writeBytes(Digests.HEX.parseHex(hex));
    }

    private void i64(long value) {
        u32((int) (value >>> 32));
        u32((int) value);
    }

    private void u32(int value) {
        bytes.write(value >>> 24);
        bytes.write(value >>> 16);
        bytes.write(value >>> 8);
        bytes.write(value);
    }
}
