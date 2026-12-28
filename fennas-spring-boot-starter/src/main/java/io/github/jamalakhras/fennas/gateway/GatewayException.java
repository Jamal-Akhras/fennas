package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.core.policy.Refusal;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;

final class GatewayException extends RuntimeException {

    static final String BUDGET_EXCEEDED = Refusal.BUDGET_EXCEEDED.code();

    static GatewayException attemptConflict() {
        return new GatewayException(
                HttpStatus.CONFLICT,
                "attempt_conflict",
                "The attempt identity is already bound to another request",
                null);
    }

    static GatewayException draining() {
        return new GatewayException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "gateway_draining",
                "The gateway is draining; this call was not admitted",
                null);
    }

    static GatewayException receiptUnavailable() {
        return new GatewayException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "receipt_unavailable",
                "Durable receipts are unavailable; request was not dispatched",
                null);
    }

    private static final Set<Integer> PASSED_ON = Set.of(400, 404, 413, 422);

    private static final long serialVersionUID = 1L;

    private final HttpStatus status;
    private final String code;
    private final @Nullable String param;
    private final @Nullable String retryAfter;
    private final boolean fallsBack;

    private GatewayException(HttpStatus status, String code, String message, @Nullable String param) {
        this(status, code, message, param, null, false);
    }

    private GatewayException(
            HttpStatus status,
            String code,
            String message,
            @Nullable String param,
            @Nullable String retryAfter,
            boolean fallsBack) {
        super(message);
        this.status = status;
        this.code = code;
        this.param = param;
        this.retryAfter = retryAfter;
        this.fallsBack = fallsBack;
    }

    static GatewayException invalidApiKey() {
        return new GatewayException(
                HttpStatus.UNAUTHORIZED, "invalid_api_key", "The Fennas API key is missing or not valid", null);
    }

    static GatewayException invalidRequest(String message, @Nullable String param) {
        return new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request", message, param);
    }

    static GatewayException requestTooLarge(int maxBytes) {
        return new GatewayException(
                HttpStatus.CONTENT_TOO_LARGE,
                "request_too_large",
                "The request body is larger than the limit of " + maxBytes + " bytes",
                null);
    }

    static GatewayException rateLimited(String message, OptionalLong retryAfterSeconds) {
        return new GatewayException(
                HttpStatus.TOO_MANY_REQUESTS,
                "rate_limited",
                message,
                null,
                retryAfterSeconds.isPresent() ? Long.toString(retryAfterSeconds.getAsLong()) : null,
                false);
    }

    static GatewayException refused(Decision.Deny denial) {
        return switch (denial.refusal()) {
            case INVALID_DATA_CLASS ->
                new GatewayException(HttpStatus.BAD_REQUEST, "invalid_data_class", denial.message(), null);
            case POLICY_DENIED -> new GatewayException(HttpStatus.FORBIDDEN, "policy_denied", denial.message(), null);
            case TOO_LARGE ->
                new GatewayException(HttpStatus.CONTENT_TOO_LARGE, "request_too_large", denial.message(), null);
            case BUDGET_EXCEEDED ->
                new GatewayException(HttpStatus.TOO_MANY_REQUESTS, BUDGET_EXCEEDED, denial.message(), null);
            case REDACTION_TIMEOUT ->
                new GatewayException(HttpStatus.INTERNAL_SERVER_ERROR, "redaction_timeout", denial.message(), null);
        };
    }

    static GatewayException auditUnavailable() {
        return new GatewayException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "audit_unavailable",
                "Fennas cannot record this request in its audit trail, so it was not sent",
                null);
    }

    static GatewayException receiptLookupUnavailable() {
        return new GatewayException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "receipt_unavailable",
                "Receipt evidence is unavailable; dispatch and charges cannot be inferred",
                null);
    }

    static GatewayException receiptNotFound() {
        return new GatewayException(
                HttpStatus.NOT_FOUND, "receipt_not_found", "No retained receipt was found for this identifier", null);
    }

    static GatewayException receiptExpired() {
        return new GatewayException(
                HttpStatus.GONE, "receipt_expired", "The tenant receipt is outside the lookup retention window", null);
    }

    static GatewayException modelNotFound() {
        return new GatewayException(
                HttpStatus.NOT_FOUND,
                "model_not_found",
                "The requested model does not exist or you do not have access to it",
                "model");
    }

    static GatewayException wrongEndpoint(String model, WireFormat format) {
        return new GatewayException(
                HttpStatus.BAD_REQUEST,
                "wrong_endpoint",
                "The model '" + model + "' is served on " + Endpoints.pathFor(format),
                "model");
    }

    static GatewayException providerUnavailable(String message, boolean timedOut, boolean fallsBack) {
        return timedOut
                ? new GatewayException(HttpStatus.GATEWAY_TIMEOUT, "provider_timeout", message, null, null, fallsBack)
                : new GatewayException(HttpStatus.BAD_GATEWAY, "provider_unavailable", message, null, null, fallsBack);
    }

    static GatewayException providerFailing(String model, long retryAfterSeconds) {
        return new GatewayException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "provider_unavailable",
                "The model '" + model + "' is unavailable because its provider keeps failing; Fennas will try it"
                        + " again in " + retryAfterSeconds + (retryAfterSeconds == 1 ? " second" : " seconds"),
                null,
                Long.toString(retryAfterSeconds),
                true);
    }

    static GatewayException providerBusy(String model) {
        return new GatewayException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "provider_busy",
                "The model '" + model + "' is answering as many calls as it can at once; try again shortly",
                null,
                null,
                true);
    }

    static GatewayException readerBusy() {
        return new GatewayException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "reader_busy",
                "Fennas is reading as many images and PDFs as it can at once; try again shortly",
                null);
    }

    static GatewayException providerError(
            int providerStatus, @Nullable String providerMessage, @Nullable String retryAfter) {
        if (providerStatus >= 500) {
            return new GatewayException(
                    HttpStatus.BAD_GATEWAY,
                    "provider_error",
                    "The provider could not complete the request",
                    null,
                    null,
                    true);
        }
        HttpStatus status = Objects.requireNonNullElse(HttpStatus.resolve(providerStatus), HttpStatus.BAD_GATEWAY);
        if (status == HttpStatus.TOO_MANY_REQUESTS) {
            return providerRateLimited(retryAfter, true);
        }
        String message = providerMessage != null && PASSED_ON.contains(providerStatus)
                ? providerMessage
                : "The provider refused the request";
        return new GatewayException(status, "provider_error", message, null, null, providerStatus == 408);
    }

    static GatewayException providerRateLimited(@Nullable String retryAfter, boolean fallsBack) {
        return new GatewayException(
                HttpStatus.TOO_MANY_REQUESTS,
                "provider_rate_limited",
                "The provider is limiting requests; try again later",
                null,
                retryAfter,
                fallsBack);
    }

    static GatewayException incompleteRateLimit(@Nullable String retryAfter) {
        return providerRateLimited(validRetryAfter(retryAfter), false);
    }

    private static @Nullable String validRetryAfter(@Nullable String value) {
        if (value == null || value.matches("[0-9]{1,19}")) {
            return value;
        }
        try {
            DateTimeFormatter.RFC_1123_DATE_TIME.parse(value);
            return value;
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    static GatewayException providerInvalidResponse(String message) {
        return new GatewayException(HttpStatus.BAD_GATEWAY, "provider_invalid_response", message, null);
    }

    static GatewayException providerRejectedCredentials() {
        return new GatewayException(
                HttpStatus.BAD_GATEWAY,
                "provider_auth_failed",
                "The provider rejected Fennas's credentials; an operator needs to check the provider key",
                null,
                null,
                true);
    }

    HttpStatus status() {
        return status;
    }

    String code() {
        return code;
    }

    @Nullable
    String param() {
        return param;
    }

    @Nullable
    String retryAfter() {
        return retryAfter;
    }

    boolean fallsBack() {
        return fallsBack;
    }

    // Spring logs resolved exceptions; provider messages can contain request values.
    @Override
    @SuppressWarnings("OverrideThrowableToString") // Keep getMessage() for the caller's HTTP response only.
    public String toString() {
        return getClass().getName() + ": " + code;
    }
}
