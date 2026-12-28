package io.github.jamalakhras.fennas.gateway;

import com.fasterxml.jackson.annotation.JsonValue;
import io.github.jamalakhras.fennas.core.audit.AttemptReceipt;
import io.github.jamalakhras.fennas.core.audit.AuditLog;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/v1/receipts")
class ReceiptsController {

    private static final int MAX_BATCH = 100;
    private static final int MAX_BATCH_BYTES = 16 * 1024;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build();

    private final Gateway gateway;
    private final ReceiptProperties properties;

    ReceiptsController(Gateway gateway, ReceiptProperties properties) {
        this.gateway = gateway;
        this.properties = properties;
    }

    @GetMapping("/by-request/{id}")
    ReceiptView byRequest(
            @PathVariable("id") String id, @RequestHeader HttpHeaders headers, HttpServletResponse response) {
        String tenant = authorize(headers, response);
        return one(tenant, new Lookup(true, uuid(id)));
    }

    @GetMapping("/by-trace/{id}")
    ReceiptView byTrace(
            @PathVariable("id") String id, @RequestHeader HttpHeaders headers, HttpServletResponse response) {
        String tenant = authorize(headers, response);
        return one(tenant, new Lookup(false, uuid(id)));
    }

    @PostMapping("/batch")
    BatchView batch(@RequestHeader HttpHeaders headers, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        String tenant = authorize(headers, response);
        List<Lookup> lookups = readBatch(request);
        AuditLog audit = audit();
        Instant now = Instant.now();
        Map<Lookup, BatchItem> found = new HashMap<>();
        return new BatchView(lookups.stream()
                .map(lookup -> found.computeIfAbsent(lookup, id -> item(audit, tenant, id, now)))
                .toList());
    }

    private String authorize(HttpHeaders headers, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        return gateway.receiptTenant(Relay.credential(headers));
    }

    private ReceiptView one(String tenant, Lookup lookup) {
        AuditLog audit = audit();
        BatchItem item = item(audit, tenant, lookup, Instant.now());
        return switch (item.status()) {
            case FOUND -> Objects.requireNonNull(item.receipt());
            case NOT_FOUND -> throw GatewayException.receiptNotFound();
            case EXPIRED -> throw GatewayException.receiptExpired();
            case UNAVAILABLE -> throw GatewayException.receiptLookupUnavailable();
        };
    }

    private AuditLog audit() {
        AuditLog audit = gateway.receiptAudit();
        if (audit == null) {
            throw GatewayException.receiptLookupUnavailable();
        }
        return audit;
    }

    private BatchItem item(AuditLog audit, String tenant, Lookup lookup, Instant now) {
        Predicate<Instant> expired = claimedAt -> properties.expired(claimedAt, now);
        AuditLog.ReceiptLookup result = lookup.byRequest()
                ? audit.lookupAttempt(tenant, lookup.id(), expired)
                : audit.lookupAttemptByTrace(tenant, lookup.id().toString(), expired);
        if (result.expired()) {
            return new BatchItem(Status.EXPIRED, null);
        }
        AttemptReceipt receipt = result.receipt();
        if (receipt == null) {
            return new BatchItem(audit.healthy() ? Status.NOT_FOUND : Status.UNAVAILABLE, null);
        }
        return new BatchItem(Status.FOUND, ReceiptView.of(receipt));
    }

    private static List<Lookup> readBatch(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(MAX_BATCH_BYTES + 1);
        if (bytes.length > MAX_BATCH_BYTES) {
            throw GatewayException.requestTooLarge(MAX_BATCH_BYTES);
        }
        JsonNode body;
        try {
            body = JSON.readTree(bytes);
        } catch (JacksonException e) {
            throw badBatch();
        }
        if (body == null || !body.isObject() || body.size() != 1) {
            throw badBatch();
        }
        JsonNode items = body.path("lookups");
        if (!items.isArray() || items.isEmpty() || items.size() > MAX_BATCH) {
            throw badBatch();
        }
        List<Lookup> lookups = new ArrayList<>(items.size());
        for (JsonNode item : items) {
            JsonNode requestId = item.path("request_id");
            JsonNode traceId = item.path("trace_id");
            if (!item.isObject() || item.size() != 1 || !(requestId.isString() || traceId.isString())) {
                throw badBatch();
            }
            lookups.add(
                    requestId.isString()
                            ? new Lookup(true, uuid(requestId.asString()))
                            : new Lookup(false, uuid(traceId.asString())));
        }
        return lookups;
    }

    private static GatewayException badBatch() {
        return GatewayException.invalidRequest(
                "lookups must have 1 to " + MAX_BATCH + " entries with exactly one request_id or trace_id", "lookups");
    }

    private static UUID uuid(String id) {
        UUID value = AttemptHeaders.uuid(id);
        if (value == null) {
            throw GatewayException.invalidRequest("Receipt identifiers must be UUIDs", "id");
        }
        return value;
    }

    private record Lookup(boolean byRequest, UUID id) {}

    record BatchView(List<BatchItem> results) {

        @Override
        public String toString() {
            return "ReceiptBatch[count=" + results.size() + "]";
        }
    }

    enum Status {
        FOUND,
        NOT_FOUND,
        EXPIRED,
        UNAVAILABLE;

        @JsonValue
        String wireName() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    record BatchItem(Status status, @Nullable ReceiptView receipt) {}
}
