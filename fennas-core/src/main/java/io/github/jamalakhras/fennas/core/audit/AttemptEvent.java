package io.github.jamalakhras.fennas.core.audit;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** A durable attempt claim or a later checkpoint of the same attempt. */
public record AttemptEvent(
        Attempt attempt,
        Instant time,
        int sequence,
        AttemptEvidence evidence,
        @Nullable ReplayKey replayKey,
        @Nullable String requestCommitment,
        @Nullable String intentHash,
        @Nullable String outcomeHash)
        implements AuditRecord {

    public static final int VERSION = 5;

    public AttemptEvent {
        Objects.requireNonNull(attempt, "attempt");
        Objects.requireNonNull(time, "time");
        Objects.requireNonNull(evidence, "evidence");
        if (sequence == 0) {
            if (!AttemptEvidence.CLAIMED.equals(evidence) || intentHash != null || outcomeHash != null) {
                throw new IllegalArgumentException("An initial attempt event must use the pending claim state");
            }
            if (requestCommitment == null) {
                throw new IllegalArgumentException("The initial attempt event must include a request commitment");
            }
            Digests.requireSha256("requestCommitment", requestCommitment);
        } else if (sequence < 0 || replayKey != null || requestCommitment != null) {
            throw new IllegalArgumentException("Only the initial attempt event can contain claim metadata");
        }
        if (intentHash != null) {
            Digests.requireSha256("intentHash", intentHash);
        }
        if (outcomeHash != null) {
            Digests.requireSha256("outcomeHash", outcomeHash);
        }
    }

    static String bodyCommitment(String requestHmac) {
        Digests.requireSha256("requestHmac", requestHmac);
        return Digests.HEX.formatHex(Digests.sha256(Digests.HEX.parseHex(requestHmac)));
    }

    @Override
    public String id() {
        return attempt.traceId();
    }

    /** Publicly verifiable commitment that does not reveal the internal lookup digests. */
    public @Nullable String claimCommitment() {
        ReplayKey key = replayKey;
        return key == null
                ? null
                : Digests.HEX.formatHex(Digests.sha256(
                        key.digest().getBytes(StandardCharsets.US_ASCII),
                        key.fingerprint().getBytes(StandardCharsets.US_ASCII),
                        key.hmacKeyId().getBytes(StandardCharsets.US_ASCII)));
    }

    public record ReplayKey(String digest, String fingerprint, String hmacKeyId) {

        public ReplayKey {
            Digests.requireSha256("digest", digest);
            Digests.requireSha256("fingerprint", fingerprint);
            Digests.requireKeyId("hmacKeyId", hmacKeyId);
        }
    }
}
