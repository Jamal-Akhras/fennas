package io.github.jamalakhras.fennas.server.admin;

import io.github.jamalakhras.fennas.core.audit.AuditUnavailableException;
import io.github.jamalakhras.fennas.core.audit.ChargeAdjustmentResult;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.gateway.Gateway;
import io.github.jamalakhras.fennas.gateway.ReceiptAdjustmentView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
@Tag(name = "Receipts", description = "Reconcile retained tenant receipts")
@RequestMapping(path = "/admin/v1", produces = MediaType.APPLICATION_JSON_VALUE)
class ReceiptAdjustmentController {

    private static final int MAX_BYTES = 1024;
    private static final String AMOUNT_FORMAT = "[0-9]{1,10}(\\.[0-9]{1,9})?";
    private static final Pattern AMOUNT = Pattern.compile(AMOUNT_FORMAT);
    private static final Pattern CURRENCY = Pattern.compile("[A-Z]{3}");
    private static final String REASON = "RECONCILIATION";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build();

    private final Gateway gateway;

    ReceiptAdjustmentController(Gateway gateway) {
        this.gateway = gateway;
    }

    @PostMapping(path = "/tenants/{tenant}/receipts/{traceId}/adjustments", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(
            summary = "Adjust a retained receipt's charge",
            description =
                    "Append and sign a charge correction without changing the original receipt. "
                            + "Use the current effective charge as a precondition; retry with the same adjustment ID and values.",
            requestBody =
                    @RequestBody(
                            required = true,
                            content = @Content(schema = @Schema(implementation = AdjustmentRequest.class))))
    @ApiResponse(responseCode = "200", description = "Signed correction, including on an identical retry")
    @ApiResponse(
            responseCode = "400",
            description = "Invalid identifiers or adjustment body",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "401",
            description = "The admin credential is missing or invalid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No retained receipt for the tenant and trace",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "409",
            description = "Charge precondition or adjustment ID conflict, or ineligible receipt",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "503",
            description = "Adjustment or admin API unavailable",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    ReceiptAdjustmentView adjust(
            @PathVariable String tenant,
            @PathVariable String traceId,
            HttpServletRequest request,
            HttpServletResponse response)
            throws IOException {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        AdjustmentRequest body = read(request);
        UUID trace;
        UUID adjustmentId;
        Money expected;
        Money corrected;
        try {
            trace = uuid(traceId);
            adjustmentId = uuid(body.adjustmentId());
            Currency currency = Currency.getInstance(body.currency());
            expected = Money.of(new BigDecimal(body.expectedCurrent()), currency);
            corrected = Money.of(new BigDecimal(body.correctedTotal()), currency);
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw badBody();
        }
        ChargeAdjustmentResult result;
        try {
            result = gateway.adjustCharge(tenant, trace.toString(), adjustmentId, expected, corrected);
        } catch (AuditUnavailableException e) {
            throw AdminException.adjustmentUnavailable();
        }
        return switch (result.state()) {
            case APPLIED, REPLAY -> signed(result);
            case NOT_FOUND -> throw AdminException.notFound("No retained receipt for the tenant and trace");
            case CONFLICT -> throw AdminException.adjustmentConflict("The charge or adjustment ID conflicts");
            case INELIGIBLE ->
                throw AdminException.adjustmentConflict("The receipt is not eligible for a charge correction");
            case CAPACITY -> throw AdminException.adjustmentUnavailable();
        };
    }

    private static ReceiptAdjustmentView signed(ChargeAdjustmentResult result) {
        ReceiptAdjustmentView proof =
                ReceiptAdjustmentView.of(Objects.requireNonNull(result.adjustment()), result.reference());
        if (proof.proof() == null) {
            throw AdminException.adjustmentUnavailable();
        }
        return proof;
    }

    private static UUID uuid(String value) {
        UUID uuid = UUID.fromString(value);
        if (!uuid.toString().equalsIgnoreCase(value)) {
            throw badBody();
        }
        return uuid;
    }

    private static AdjustmentRequest read(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw badBody();
        }
        JsonNode json;
        try {
            json = JSON.readTree(bytes);
        } catch (JacksonException e) {
            throw badBody();
        }
        if (json == null || !json.isObject() || json.size() != 5) {
            throw badBody();
        }
        String id = requiredText(json, "adjustment_id");
        String expected = requiredText(json, "expected_current");
        String corrected = requiredText(json, "corrected_total");
        String currency = requiredText(json, "currency");
        String reason = requiredText(json, "reason");
        if (!AMOUNT.matcher(expected).matches()
                || !AMOUNT.matcher(corrected).matches()
                || !CURRENCY.matcher(currency).matches()
                || !REASON.equals(reason)) {
            throw badBody();
        }
        return new AdjustmentRequest(id, expected, corrected, currency, reason);
    }

    private static String requiredText(JsonNode json, String key) {
        JsonNode field = json.path(key);
        if (!field.isString()) {
            throw badBody();
        }
        return field.asString();
    }

    private static AdminException badBody() {
        return AdminException.badQuery("Invalid charge adjustment body");
    }

    @Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
    record AdjustmentRequest(
            @Schema(name = "adjustment_id", format = "uuid", requiredMode = Schema.RequiredMode.REQUIRED)
            String adjustmentId,

            @Schema(name = "expected_current", pattern = AMOUNT_FORMAT, requiredMode = Schema.RequiredMode.REQUIRED)
            String expectedCurrent,

            @Schema(name = "corrected_total", pattern = AMOUNT_FORMAT, requiredMode = Schema.RequiredMode.REQUIRED)
            String correctedTotal,

            @Schema(pattern = "[A-Z]{3}", requiredMode = Schema.RequiredMode.REQUIRED)
            String currency,

            @Schema(allowableValues = REASON, requiredMode = Schema.RequiredMode.REQUIRED)
            String reason) {}
}
