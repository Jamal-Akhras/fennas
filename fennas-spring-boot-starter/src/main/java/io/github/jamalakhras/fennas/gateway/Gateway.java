package io.github.jamalakhras.fennas.gateway;

import io.github.jamalakhras.fennas.core.audit.AuditLog;
import io.github.jamalakhras.fennas.core.audit.AuditRecord;
import io.github.jamalakhras.fennas.core.audit.AuditUnavailableException;
import io.github.jamalakhras.fennas.core.audit.Fingerprint;
import io.github.jamalakhras.fennas.core.audit.Intent;
import io.github.jamalakhras.fennas.core.audit.Outcome;
import io.github.jamalakhras.fennas.core.audit.Redactions;
import io.github.jamalakhras.fennas.core.auth.KeyRing;
import io.github.jamalakhras.fennas.core.budget.Budget;
import io.github.jamalakhras.fennas.core.budget.BudgetStore;
import io.github.jamalakhras.fennas.core.budget.Reservation;
import io.github.jamalakhras.fennas.core.config.AuditSettings;
import io.github.jamalakhras.fennas.core.config.GatewayConfig;
import io.github.jamalakhras.fennas.core.config.GatewayConfig.Route;
import io.github.jamalakhras.fennas.core.config.OutputTokens;
import io.github.jamalakhras.fennas.core.config.Provider;
import io.github.jamalakhras.fennas.core.config.SecretRef;
import io.github.jamalakhras.fennas.core.config.Tenant;
import io.github.jamalakhras.fennas.core.config.TenantKey;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.limit.CircuitBreakers;
import io.github.jamalakhras.fennas.core.limit.Concurrency;
import io.github.jamalakhras.fennas.core.limit.Limits;
import io.github.jamalakhras.fennas.core.limit.RateLimiter;
import io.github.jamalakhras.fennas.core.money.Money;
import io.github.jamalakhras.fennas.core.money.PriceCatalog;
import io.github.jamalakhras.fennas.core.money.Usage;
import io.github.jamalakhras.fennas.core.policy.Admission;
import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.core.policy.GuardStep;
import io.github.jamalakhras.fennas.core.policy.Refusal;
import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Placeholders;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import io.github.jamalakhras.fennas.core.redact.ScanTimeoutException;
import io.github.jamalakhras.fennas.providers.ChatRequest;
import io.github.jamalakhras.fennas.providers.InvalidProviderResponseException;
import io.github.jamalakhras.fennas.providers.InvalidRequestException;
import io.github.jamalakhras.fennas.providers.ProviderClient;
import io.github.jamalakhras.fennas.providers.ProviderResponse;
import io.github.jamalakhras.fennas.providers.ProviderStream;
import io.github.jamalakhras.fennas.providers.ProviderUnavailableException;
import io.github.jamalakhras.fennas.providers.StreamRewriter;
import io.github.jamalakhras.fennas.providers.UsageReader;
import io.micrometer.core.instrument.Metrics;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

/**
 * The gateway behind the starter's endpoints. It checks the tenant key, applies the policy, budget and redaction, calls
 * the provider and writes the audit trail.
 *
 * <p>The starter creates one and closes it with the application context. Inject it to read the running config or to
 * reload it.
 */
public final class Gateway implements AutoCloseable {

    static final String DATA_CLASS_HEADER = "X-Fennas-Data-Class";
    static final String ANTHROPIC_BETA_HEADER = "anthropic-beta";
    static final long PROMPT_OVERHEAD_TOKENS = 1_024;
    static final long IMAGE_TOKENS = 5_000;
    static final String OUTPUT_LIMITED_HEADER = "X-Fennas-Output-Limited";
    static final String COST_MAX_HEADER = "X-Fennas-Cost-Max";
    static final String COST_HEADER = "X-Fennas-Cost";
    static final String DRY_RUN_HEADER = "X-Fennas-Dry-Run";
    static final String ERROR_HEADER = "X-Fennas-Error";
    static final String PERSONAL_DATA_STEP = "personal-data";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration WARNING_INTERVAL = Duration.ofMinutes(1);

    private static final Logger log = LoggerFactory.getLogger(Gateway.class);

    private final Function<String, @Nullable String> environment;
    private final ProviderClient client;
    private final BudgetStore budgets;
    private final @Nullable AuditLog audit;
    private final Clock clock;
    private final int maxRequestBytes;
    private final Duration maxStreamDuration;
    private final Duration maxScanTime;
    private final Tracer tracer;
    private final AttachmentReading attachments;
    private final RateLimiter limiter = new RateLimiter(System::nanoTime);
    private final Concurrency providerCalls = new Concurrency();
    private final CircuitBreakers breakers = new CircuitBreakers(System::nanoTime);
    private final GatewayMetrics metrics = new GatewayMetrics(Metrics.globalRegistry);
    private final Map<String, Long> warnings = new ConcurrentHashMap<>();
    private final ConfigStore store;
    private volatile Snapshot current;

    Gateway(
            LoadedConfig loaded,
            Function<String, @Nullable String> environment,
            ProviderClient client,
            BudgetStore budgets,
            @Nullable AuditLog audit,
            Clock clock,
            int maxRequestBytes,
            Duration maxStreamDuration,
            Duration maxScanTime,
            Tracer tracer) {
        this(
                loaded,
                environment,
                client,
                budgets,
                audit,
                clock,
                maxRequestBytes,
                maxStreamDuration,
                maxScanTime,
                tracer,
                AttachmentReading.none());
    }

    Gateway(
            LoadedConfig loaded,
            Function<String, @Nullable String> environment,
            ProviderClient client,
            BudgetStore budgets,
            @Nullable AuditLog audit,
            Clock clock,
            int maxRequestBytes,
            Duration maxStreamDuration,
            Duration maxScanTime,
            Tracer tracer,
            AttachmentReading attachments) {
        this.attachments = attachments;
        this.environment = environment;
        this.store = new FileConfigStore(loaded.path());
        this.current = new Snapshot(loaded, environment);
        warnAboutMonitoredDataClasses(current.config());
        this.client = client;
        this.budgets = budgets;
        this.audit = audit;
        this.clock = clock;
        this.maxRequestBytes = maxRequestBytes;
        this.maxStreamDuration = maxStreamDuration;
        this.maxScanTime = maxScanTime;
        this.tracer = tracer;
        metrics.watch(current.config(), budgets, providerCalls);
    }

    Optional<Result> complete(
            String traceId,
            WireFormat endpoint,
            Optional<String> credential,
            InputStream body,
            Function<String, @Nullable String> clientHeaders,
            StreamTarget target) {
        Snapshot snapshot = current;
        TenantKey caller = snapshot.authenticate(credential);
        Span request = tracer.currentSpan();
        if (request != null) {
            request.tag("fennas.trace_id", traceId);
            request.tag("fennas.tenant", caller.tenant());
        }
        try (RateLimiter.Permit permit = admit(snapshot, caller.tenant())) {
            return call(traceId, snapshot, caller, permit, endpoint, body, clientHeaders, target);
        }
    }

    private RateLimiter.Permit admit(Snapshot snapshot, String tenant) {
        Tenant settings = snapshot.config().tenants().get(tenant);
        return switch (limiter.admit(tenant, settings == null ? Limits.NONE : settings.limits())) {
            case RateLimiter.Permit permit -> permit;
            case RateLimiter.Limited limited -> throw rateLimited(tenant, limited);
        };
    }

    private GatewayException rateLimited(String tenant, RateLimiter.Limited limited) {
        String limit = limited.limit().configName();
        Metrics.counter(GatewayMetrics.LIMITS_REFUSED, "tenant", tenant, "limit", limit)
                .increment();
        if (firstWarningThisMinute("tenant." + tenant + "." + limit)) {
            log.warn("Tenant '{}' is over its {} limit of {}", tenant, limit, limited.value());
        }
        return GatewayException.rateLimited(limited.message(), limited.retryAfterSeconds());
    }

    private Concurrency.Slot occupy(Route route) {
        Long limit = route.provider().concurrent();
        return providerCalls.take(route.providerName(), limit).orElseThrow(() -> {
            Metrics.counter(GatewayMetrics.PROVIDERS_BUSY, "provider", route.providerName())
                    .increment();
            if (firstWarningThisMinute("provider." + route.providerName())) {
                log.warn("Provider '{}' is at its limit of {} concurrent calls", route.providerName(), limit);
            }
            return GatewayException.providerBusy(route.model());
        });
    }

    private CircuitBreakers.Pass admitTo(Route route) {
        return switch (breakers.admit(route.providerName())) {
            case CircuitBreakers.Pass pass -> pass;
            case CircuitBreakers.Open open ->
                throw GatewayException.providerFailing(route.model(), open.retryAfterSeconds());
        };
    }

    private static void report(Route route, CircuitBreakers.Pass breaker, boolean answered) {
        switch (answered ? breaker.succeeded() : breaker.failed()) {
            case OPENED ->
                log.warn(
                        "Provider '{}' failed {} times in a row; calls skip it for {}",
                        route.providerName(),
                        CircuitBreakers.FAILURES,
                        CircuitBreakers.OPEN);
            case CLOSED -> log.info("Provider '{}' is answering again", route.providerName());
            case NONE -> {}
        }
    }

    private static void warnAboutMonitoredDataClasses(GatewayConfig config) {
        for (String policy : config.policiesOnlyMonitoringDataClasses()) {
            log.warn(
                    "Policy '{}' only monitors its data-class guard, so requests can reach regions it would refuse",
                    policy);
        }
    }

    private void countMonitoredRefusals(Call call) {
        String tenant = call.caller().tenant();
        for (GuardStep step : call.admission().steps()) {
            if (step.monitored() && step.decision() instanceof Decision.Deny denial) {
                Metrics.counter(
                                GatewayMetrics.GUARDS_MONITORED,
                                "tenant",
                                tenant,
                                "model",
                                call.route().model(),
                                "provider",
                                call.route().providerName(),
                                "guard",
                                step.guard())
                        .increment();
                if (firstWarningThisMinute("monitored." + tenant + "." + step.guard())) {
                    log.warn(
                            "Guard '{}' would have refused a request from tenant '{}': {}",
                            step.guard(),
                            tenant,
                            denial.message());
                }
            }
        }
    }

    private boolean firstWarningThisMinute(String warning) {
        long now = System.nanoTime();
        Long warned = warnings.get(warning);
        if (warned != null && now - warned < WARNING_INTERVAL.toNanos()) {
            return false;
        }
        warnings.put(warning, now);
        return true;
    }

    private Optional<Result> call(
            String traceId,
            Snapshot snapshot,
            TenantKey caller,
            RateLimiter.Permit permit,
            WireFormat endpoint,
            InputStream body,
            Function<String, @Nullable String> clientHeaders,
            StreamTarget target) {
        byte[] requestBody = read(body);
        ChatRequest request = parse(requestBody);
        GatewayConfig config = snapshot.config();
        Route route = config.route(caller.tenant(), request.model())
                .orElseThrow(() -> GatewayException.modelNotFound(request.model()));
        if (route.provider().format() != endpoint) {
            throw GatewayException.wrongEndpoint(route.model(), route.provider().format());
        }
        String user = userOf(config, caller, clientHeaders);
        Admission admission = traced(
                "fennas.guards", () -> admission(config, caller, route, request, requestBody.length, clientHeaders));
        Scanned scanned = traced(
                "fennas.redaction", () -> scan(caller.tenant(), request, endpoint, admission, requestBody.length));
        Call call = new Call(
                traceId, snapshot, caller, permit, endpoint, route, scanned.admission(), scanned.redactor(), user);
        if (call.admission().decision() instanceof Decision.Deny denial) {
            throw refuse(call, requestBody, denial);
        }
        boolean showCosts = showsCosts(call);
        boolean dryRun = "true".equalsIgnoreCase(clientHeaders.apply(DRY_RUN_HEADER));
        if (dryRun && !showCosts) {
            throw refuse(
                    call,
                    requestBody,
                    new Decision.Deny(Refusal.POLICY_DENIED, "Dry runs are only for tenants with showCosts: true"));
        }
        if (dryRun) {
            Budgeted budgeted = reserve(call, requestBody, scanned.request(), true);
            return Optional.of(dryRun(call, requestBody, budgeted, headers(route, budgeted, showCosts)));
        }
        GatewayException failure;
        try {
            return attempt(call, requestBody, request, scanned.request(), clientHeaders, target, showCosts);
        } catch (GatewayException e) {
            if (!e.fallsBack()) {
                throw e;
            }
            failure = e;
        }
        Call failed = call;
        String reason = failure.code();
        int attempts = 1;
        for (Route fallback : config.fallbacks(route)) {
            String provider = failed.route().providerName();
            Metrics.counter(GatewayMetrics.FALLBACKS, "model", route.model(), "provider", provider, "reason", reason)
                    .increment();
            log.info(
                    "Request {} moves on from provider {} ({}) to model {}",
                    traceId,
                    provider,
                    reason,
                    fallback.model());
            Admission checked = traced(
                    "fennas.guards",
                    () -> admission(config, caller, fallback, request, requestBody.length, clientHeaders));
            GuardStep step = scanned.step();
            if (checked.admitted() && step != null) {
                checked = checked.after(step);
            }
            Call next = call.fallback(traceId + "." + ++attempts, fallback, checked);
            failed = next;
            if (next.admission().decision() instanceof Decision.Deny denial) {
                refuse(next, requestBody, denial);
                reason = denial.refusal().code();
                continue;
            }
            try {
                return attempt(next, requestBody, request, scanned.request(), clientHeaders, target, showCosts);
            } catch (GatewayException e) {
                if (e.fallsBack()) {
                    failure = e;
                } else if (!e.code().equals(GatewayException.BUDGET_EXCEEDED)) {
                    throw e;
                }
                reason = e.code();
            }
        }
        throw failure;
    }

    private static Admission admission(
            GatewayConfig config,
            TenantKey caller,
            Route route,
            ChatRequest request,
            long size,
            Function<String, @Nullable String> clientHeaders) {
        return config.admit(
                caller.tenant(),
                route,
                clientHeaders.apply(DATA_CLASS_HEADER),
                size,
                request.review(
                        route.provider().format(),
                        clientHeaders.apply(ANTHROPIC_BETA_HEADER),
                        route.provider().extraFields()));
    }

    private Optional<Result> attempt(
            Call call,
            byte[] requestBody,
            ChatRequest request,
            ChatRequest scanned,
            Function<String, @Nullable String> clientHeaders,
            StreamTarget target,
            boolean showCosts) {
        Route route = call.route();
        try (CircuitBreakers.Pass breaker = admitTo(route)) {
            Concurrency.Slot slot = occupy(route);
            try {
                Budgeted budgeted = traced("fennas.budget", () -> reserve(call, requestBody, scanned, false));
                Map<String, String> headers = headers(route, budgeted, showCosts);
                Reservation reservation = budgeted.reservation();
                try {
                    recordIntent(
                            call,
                            requestBody,
                            Decision.ALLOW,
                            reservation == null ? null : reservation.amount(),
                            budgeted.forwarded());
                } catch (GatewayException e) {
                    if (reservation != null) {
                        budgets.settle(reservation, nothing(route));
                    }
                    throw e;
                }
                if (request.isStreaming()) {
                    stream(
                            call,
                            breaker,
                            budgeted,
                            clientHeaders,
                            target,
                            request.wantsStreamUsage(),
                            headers,
                            showCosts);
                    return Optional.empty();
                }
                Sent sent = send(call, breaker, budgeted.forwarded(), reservation, clientHeaders);
                if (showCosts) {
                    headers.put(COST_HEADER, sent.charge().toString());
                }
                return Optional.of(new Result(
                        sent.response().status(), new String(sent.response().body(), StandardCharsets.UTF_8), headers));
            } finally {
                slot.close();
            }
        }
    }

    private Scanned scan(
            String tenant, ChatRequest request, WireFormat endpoint, Admission admission, int requestBytes) {
        if (!admission.admitted() || !admission.scans()) {
            return new Scanned(request, admission, null, null);
        }
        long started = System.nanoTime();
        AttachmentReading.Read read = null;
        if (admission.readsAttachments()) {
            read = attachments.read(tenant, request.attachments(endpoint), admission.dataClass());
            Decision refused = read.refusal();
            if (refused != null) {
                GuardStep step =
                        new GuardStep(PERSONAL_DATA_STEP, refused, Duration.ofNanos(System.nanoTime() - started));
                return new Scanned(request, admission.after(step), null, step);
            }
        }
        Redactor redactor = new Redactor(admission.refuse(), admission.redact(), maxScanTime);
        ChatRequest redacted = request;
        Decision decision;
        try {
            ChatRequest scannedRequest = read == null
                    ? request.redacted(endpoint, redactor)
                    : request.redacted(endpoint, redactor, read.texts());
            redacted = scannedRequest;
            decision = redactor.refused()
                    .map(detector -> refusal(detector, admission.dataClass()))
                    .or(() -> scannedRequest.fixedMatch().map(match -> refusal(match, admission)))
                    .orElse(Decision.ALLOW);
        } catch (ScanTimeoutException e) {
            if (Detector.builtIn(e.detector()).isPresent()) {
                log.warn(
                        "The '{}' detector took longer than fennas.max-scan-time ({}) on a large request;"
                                + " raise fennas.max-scan-time if requests this large are expected",
                        e.detector(),
                        maxScanTime);
            } else {
                log.warn(
                        "The '{}' detector took longer than fennas.max-scan-time ({}); fix its pattern",
                        e.detector(),
                        maxScanTime);
            }
            decision = Decision.deny(
                    Refusal.REDACTION_TIMEOUT,
                    "Fennas could not finish checking this request for personal data within " + maxScanTime
                            + ", because the '" + e.detector() + "' detector took too long, so it was not sent");
        }
        if (read != null
                && !(decision instanceof Decision.Deny)
                && !redacted.coverings().isEmpty()) {
            AttachmentReading.Covered covered =
                    attachments.cover(tenant, redacted.coverings(), read.deadline(), admission.dataClass());
            Decision refused = covered.refusal();
            if (refused == null) {
                refused = tooLarge(redacted.coverings(), covered.attachments(), requestBytes);
            }
            if (refused == null) {
                redacted = redacted.withAttachments(covered.attachments());
            } else {
                decision = refused;
            }
        }
        GuardStep step = new GuardStep(PERSONAL_DATA_STEP, decision, Duration.ofNanos(System.nanoTime() - started));
        return new Scanned(redacted, admission.after(step), redactor, step);
    }

    private @Nullable Decision tooLarge(
            List<ChatRequest.Covering> coverings, List<Attachment> covered, int requestBytes) {
        long size = requestBytes;
        Attachment largest = null;
        for (int i = 0; i < covered.size(); i++) {
            size += covered.get(i).data().length()
                    - coverings.get(i).attachment().data().length();
            if (largest == null && size > maxRequestBytes) {
                largest = covered.get(i);
            }
        }
        if (largest == null) {
            return null;
        }
        return Decision.deny(
                Refusal.TOO_LARGE,
                "Covering the values in the " + largest.kind() + " at '" + Decision.quote(largest.path())
                        + "' makes the request " + size + " bytes, more than the limit of " + maxRequestBytes);
    }

    private record Scanned(
            ChatRequest request,
            Admission admission,
            @Nullable Redactor redactor,
            @Nullable GuardStep step) {}

    private static Decision refusal(Detector detector, @Nullable String dataClass) {
        String forClass = dataClass == null ? "" : " for data class '" + dataClass + "'";
        return Decision.deny(
                Refusal.POLICY_DENIED,
                "This request contains " + detector.description() + ", which this policy refuses" + forClass);
    }

    private static Decision refusal(ChatRequest.FixedMatch match, Admission admission) {
        String dataClass = admission.dataClass();
        String forClass = dataClass == null ? "" : " for data class '" + dataClass + "'";
        String where = switch (match.kind()) {
            case VALUE -> "in '" + Decision.quote(match.path()) + "'";
            case KEY -> "in a key of '" + Decision.quote(match.path()) + "'";
            case IMAGE -> "in the image at '" + Decision.quote(match.path()) + "'";
            case PDF -> "in the PDF at '" + Decision.quote(match.path()) + "'";
        };
        boolean inFile =
                match.kind() == ChatRequest.FixedMatch.Kind.IMAGE || match.kind() == ChatRequest.FixedMatch.Kind.PDF;
        String ending = inFile && admission.refuse().contains(match.detector())
                ? ", which this policy refuses"
                : ", where Fennas cannot replace it, so this policy refuses it";
        return Decision.deny(
                Refusal.POLICY_DENIED,
                "This request contains " + match.detector().description() + " " + where + ending + forClass);
    }

    private static Map<String, String> headers(Route route, Budgeted budgeted, boolean showCosts) {
        Map<String, String> headers = new LinkedHashMap<>();
        budgeted.outputLimitedTo().ifPresent(tokens -> headers.put(OUTPUT_LIMITED_HEADER, Long.toString(tokens)));
        if (showCosts && budgeted.forwarded().maxOutputTokens().isPresent()) {
            headers.put(
                    COST_MAX_HEADER, mostItCanCost(route, budgeted.forwarded()).toString());
        }
        return headers;
    }

    private Result dryRun(Call call, byte[] requestBody, Budgeted budgeted, Map<String, String> headers) {
        Route route = call.route();
        ChatRequest.Forwarded forwarded = budgeted.forwarded();
        recordIntent(call, requestBody, Decision.ALLOW, null, forwarded);
        recordOutcome(
                call, Outcome.Result.DRY_RUN, null, Optional.empty(), nothing(route), Duration.ZERO, trail -> null);
        OptionalLong output = forwarded.maxOutputTokens();
        String priceCatalog = route.definition().priceCatalog();
        Estimate estimate = new Estimate(
                "fennas.estimate",
                route.model(),
                inputTokens(forwarded),
                output.isPresent() ? output.getAsLong() * forwarded.choices() : null,
                headers.get(COST_MAX_HEADER),
                priceCatalog == null
                        ? "config"
                        : "the " + priceCatalog + " price catalog, "
                                + PriceCatalog.bundled().version());
        return new Result(200, JSON.writeValueAsString(estimate), headers);
    }

    private record Estimate(
            String object,
            String model,
            long inputTokens,
            @Nullable Long outputTokens,
            @Nullable String maxCost,
            String price) {}

    List<String> models(WireFormat endpoint, Optional<String> credential) {
        Snapshot snapshot = current;
        return snapshot.config().routes(snapshot.authenticate(credential).tenant()).stream()
                .filter(route -> route.provider().format() == endpoint)
                .map(Route::model)
                .toList();
    }

    private Sent send(
            Call call,
            CircuitBreakers.Pass breaker,
            ChatRequest.Forwarded forwarded,
            @Nullable Reservation reservation,
            Function<String, @Nullable String> clientHeaders) {
        Route route = call.route();
        Money charge = reservation == null ? nothing(route) : reservation.amount();
        Outcome.Result result = Outcome.Result.UNREACHABLE;
        ProviderResponse response = null;
        Optional<Usage> usage = Optional.empty();
        Instant started = clock.instant();
        Span span = providerSpan(call);
        try {
            response = client.send(
                    route.provider(),
                    call.snapshot().providerKeys().get(route.providerName()),
                    forwarded.body(),
                    clientHeaders);
            report(route, breaker, response.status() < 500);
            result = Outcome.Result.RESPONDED;
            if (succeeded(response.status())) {
                usage = UsageReader.read(call.endpoint(), response.body());
            }
            charge = costOf(route, response, usage, charge);
            if (!succeeded(response.status())) {
                throw unsuccessful(route, response, call.placeholders());
            }
            return new Sent(response.withModel(route.model()).restored(call.endpoint(), call.placeholders()), charge);
        } catch (InvalidProviderResponseException e) {
            result = Outcome.Result.INVALID_RESPONSE;
            log.warn("Provider {} sent an invalid response: {}", route.providerName(), e.getMessage());
            throw GatewayException.providerInvalidResponse(String.valueOf(e.getMessage()));
        } catch (ProviderUnavailableException e) {
            report(route, breaker, false);
            result = e.timedOut() ? Outcome.Result.TIMED_OUT : Outcome.Result.UNREACHABLE;
            if (!e.timedOut()) {
                charge = nothing(route);
            }
            log.warn("Provider {} is unavailable: {}", route.providerName(), e.getMessage());
            throw GatewayException.providerUnavailable(String.valueOf(e.getMessage()), e.timedOut());
        } finally {
            ProviderResponse answered = response;
            endProviderSpan(span, result, answered == null ? null : answered.status(), usage);
            if (reservation != null) {
                budgets.settle(reservation, charge);
            }
            usage.ifPresent(used -> call.permit().charge(used.totalTokens()));
            recordOutcome(
                    call,
                    result,
                    answered == null ? null : answered.status(),
                    usage,
                    charge,
                    Duration.between(started, clock.instant()),
                    trail -> answered == null ? null : trail.hmac(answered.body()));
        }
    }

    private void stream(
            Call call,
            CircuitBreakers.Pass breaker,
            Budgeted budgeted,
            Function<String, @Nullable String> clientHeaders,
            StreamTarget target,
            boolean relayUsage,
            Map<String, String> headers,
            boolean showCosts) {
        Route route = call.route();
        Reservation reservation = budgeted.reservation();
        Money charge = reservation == null ? nothing(route) : reservation.amount();
        Outcome.Result result = Outcome.Result.UNREACHABLE;
        Integer status = null;
        Optional<Usage> usage = Optional.empty();
        Fingerprint fingerprint = audit == null ? null : audit.fingerprint();
        Instant started = clock.instant();
        long deadline = System.nanoTime() + maxStreamDuration.toNanos();
        ProviderStream stream = null;
        boolean opened = false;
        Span span = providerSpan(call);
        try {
            stream = client.stream(
                    route.provider(),
                    call.snapshot().providerKeys().get(route.providerName()),
                    budgeted.forwarded().body(),
                    clientHeaders);
            status = stream.status();
            report(route, breaker, stream.status() < 500);
            result = Outcome.Result.RESPONDED;
            if (!succeeded(stream.status())) {
                charge = nothing(route);
                throw unsuccessful(route, stream.whole(), call.placeholders());
            }
            StreamRewriter rewriter =
                    new StreamRewriter(call.endpoint(), route.model(), relayUsage, call.placeholders());
            target.open(headers);
            opened = true;
            List<String> event = stream.nextEvent(remaining(deadline));
            boolean first = true;
            while (event != null) {
                Optional<byte[]> relayed = rewriter.rewrite(event);
                if (relayed.isPresent()) {
                    target.write(relayed.get());
                    if (first) {
                        first = false;
                        metrics.firstEvent(route, Duration.between(started, clock.instant()));
                    }
                    if (fingerprint != null) {
                        fingerprint.add(relayed.get());
                    }
                }
                event = stream.nextEvent(remaining(deadline));
            }
            Optional<byte[]> rest = rewriter.finish();
            if (rest.isPresent()) {
                target.write(rest.get());
                if (fingerprint != null) {
                    fingerprint.add(rest.get());
                }
            }
            usage = rewriter.usage();
            if (usage.isPresent()) {
                long webSearches = route.definition().offersWebSearch() ? rewriter.webSearches() : 0;
                charge = route.definition()
                        .price()
                        .costOf(usage.get(), rewriter.reasoningTokens(), webSearches, rewriter.cacheWrite1hTokens());
            } else {
                log.warn("Provider {} streamed no token usage; charging the full reservation", route.providerName());
            }
            if (showCosts) {
                target.write((": fennas-cost " + charge + "\n\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            result = Outcome.Result.CLIENT_CLOSED;
            log.info("The client of request {} closed the stream", call.traceId());
        } catch (InvalidProviderResponseException e) {
            if (!opened) {
                result = Outcome.Result.INVALID_RESPONSE;
                log.warn("Provider {} sent an invalid response: {}", route.providerName(), e.getMessage());
                throw GatewayException.providerInvalidResponse(String.valueOf(e.getMessage()));
            }
            result = Outcome.Result.INTERRUPTED;
            endEarly(call, target, deadline, e);
        } catch (ProviderUnavailableException e) {
            if (!opened) {
                report(route, breaker, false);
                result = e.timedOut() ? Outcome.Result.TIMED_OUT : Outcome.Result.UNREACHABLE;
                if (!e.timedOut()) {
                    charge = nothing(route);
                }
                log.warn("Provider {} is unavailable: {}", route.providerName(), e.getMessage());
                throw GatewayException.providerUnavailable(String.valueOf(e.getMessage()), e.timedOut());
            }
            result = Outcome.Result.INTERRUPTED;
            endEarly(call, target, deadline, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            result = Outcome.Result.INTERRUPTED;
        } finally {
            endProviderSpan(span, result, status, usage);
            if (stream != null) {
                stream.close();
            }
            if (reservation != null) {
                budgets.settle(reservation, charge);
            }
            usage.ifPresent(used -> call.permit().charge(used.totalTokens()));
            String streamed = opened && fingerprint != null ? fingerprint.hex() : null;
            recordOutcome(
                    call, result, status, usage, charge, Duration.between(started, clock.instant()), trail -> streamed);
        }
    }

    private <T> T traced(String name, Supplier<T> work) {
        Span span = tracer.nextSpan().name(name).start();
        Tracer.SpanInScope scope = tracer.withSpan(span);
        try {
            return work.get();
        } catch (GatewayException e) {
            span.tag("fennas.refused", e.code());
            throw e;
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            scope.close();
            span.end();
        }
    }

    private void appendTraced(AuditLog trail, AuditRecord record) {
        Span span = tracer.nextSpan().name("fennas.audit").start();
        try {
            trail.append(record);
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }

    private Span providerSpan(Call call) {
        Route route = call.route();
        return tracer.spanBuilder()
                .name("chat " + route.upstream())
                .kind(Span.Kind.CLIENT)
                .tag("gen_ai.operation.name", "chat")
                .tag("gen_ai.provider.name", route.providerName())
                .tag("gen_ai.request.model", route.upstream())
                .tag("fennas.model", route.model())
                .tag("fennas.trace_id", call.traceId())
                .start();
    }

    private static void endProviderSpan(
            Span span, Outcome.Result result, @Nullable Integer status, Optional<Usage> usage) {
        span.tag("fennas.result", result.code());
        if (status != null) {
            span.tag("http.response.status_code", status.toString());
        }
        usage.ifPresent(used -> {
            span.tag("gen_ai.usage.input_tokens", Long.toString(used.inputTokens()));
            span.tag("gen_ai.usage.output_tokens", Long.toString(used.outputTokens()));
        });
        span.end();
    }

    private static Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(1, deadline - System.nanoTime()));
    }

    private void endEarly(Call call, StreamTarget target, long deadline, RuntimeException cause) {
        String message = System.nanoTime() >= deadline
                ? "The stream lasted longer than " + maxStreamDuration
                : String.valueOf(cause.getMessage());
        log.warn("Stream from provider {} ended early: {}", call.route().providerName(), message);
        try {
            target.write(StreamErrors.event(call.endpoint(), message));
        } catch (IOException e) {
            log.debug("Could not tell the client that request {} ended early", call.traceId(), e);
        }
    }

    private static GatewayException unsuccessful(Route route, ProviderResponse response, Placeholders placeholders) {
        if (response.status() == 401 || response.status() == 403) {
            log.error(
                    "Provider {} rejected Fennas's credentials with status {}",
                    route.providerName(),
                    response.status());
            return GatewayException.providerRejectedCredentials();
        }
        log.warn(
                "Provider {} answered with status {}: {}",
                route.providerName(),
                response.status(),
                response.errorMessage().orElse("no message"));
        return GatewayException.providerError(
                response.status(),
                response.errorMessage().map(placeholders::restore).orElse(null),
                response.retryAfter());
    }

    private byte[] read(InputStream body) {
        try {
            byte[] bytes = body.readNBytes(maxRequestBytes + 1);
            if (bytes.length > maxRequestBytes) {
                throw GatewayException.requestTooLarge(maxRequestBytes);
            }
            return bytes;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the request body", e);
        }
    }

    private static ChatRequest parse(byte[] body) {
        try {
            return ChatRequest.parse(body);
        } catch (InvalidRequestException e) {
            throw GatewayException.invalidRequest(String.valueOf(e.getMessage()), e.param());
        }
    }

    private static ChatRequest.Forwarded forward(
            ChatRequest request, Route route, WireFormat endpoint, @Nullable OutputTokens limits, boolean budgeted) {
        try {
            return request.forward(
                    route.upstream(), endpoint, limits, route.definition().maxWebSearches(), budgeted);
        } catch (InvalidRequestException e) {
            throw GatewayException.invalidRequest(String.valueOf(e.getMessage()), e.param());
        }
    }

    private Budgeted reserve(Call call, byte[] requestBody, ChatRequest request, boolean dryRun) {
        Route route = call.route();
        OutputTokens limits = route.definition().maxOutputTokens();
        String tenantName = call.caller().tenant();
        Tenant tenant = call.snapshot().config().tenants().get(tenantName);
        Budget budget = tenant == null ? null : tenant.budget();
        ChatRequest.Forwarded forwarded = forward(request, route, call.endpoint(), limits, budget != null);
        if (budget == null) {
            return new Budgeted(forwarded, null, OptionalLong.empty());
        }
        if (limits == null) {
            throw new IllegalStateException("Budgeted model " + route.model() + " has no output cap");
        }
        Money mostItCanCost = mostItCanCost(route, forwarded);
        Optional<Reservation> reservation = hold(tenantName, budget, mostItCanCost, dryRun);
        if (reservation.isPresent()) {
            return new Budgeted(forwarded, reservation.get(), OptionalLong.empty());
        }
        long fits = route.definition()
                        .price()
                        .outputTokensWithin(
                                budgets.available(tenantName, budget), inputTokens(forwarded), forwarded.webSearches())
                / forwarded.choices();
        long lowest = Math.max(limits.floor(), request.thinkingBudget() + 1);
        long asked = forwarded.maxOutputTokens().orElse(limits.cap());
        if (fits >= lowest && fits < asked) {
            ChatRequest.Forwarded smaller = forward(request, route, call.endpoint(), limits.loweredTo(fits), true);
            Optional<Reservation> lowered = hold(tenantName, budget, mostItCanCost(route, smaller), dryRun);
            if (lowered.isPresent()) {
                return new Budgeted(smaller, lowered.get(), OptionalLong.of(fits));
            }
        }
        throw refuse(
                call,
                requestBody,
                new Decision.Deny(
                        Refusal.BUDGET_EXCEEDED,
                        "This request could cost up to " + mostItCanCost + ", which this tenant's "
                                + budget.period().configName() + " budget of " + budget.limit()
                                + " cannot cover, even with a shorter answer"));
    }

    private Optional<Reservation> hold(String tenant, Budget budget, Money amount, boolean dryRun) {
        if (!dryRun) {
            return budgets.reserve(tenant, budget, amount);
        }
        return budgets.available(tenant, budget).compareTo(amount) >= 0
                ? Optional.of(new Reservation(tenant, budget, amount))
                : Optional.empty();
    }

    private static long inputTokens(ChatRequest.Forwarded forwarded) {
        return forwarded.size() + PROMPT_OVERHEAD_TOKENS + Math.multiplyExact(IMAGE_TOKENS, forwarded.inlineImages());
    }

    private static Money mostItCanCost(Route route, ChatRequest.Forwarded forwarded) {
        long output = Math.multiplyExact(forwarded.maxOutputTokens().orElse(0), forwarded.choices());
        return route.definition().price().mostFor(inputTokens(forwarded), output, forwarded.webSearches());
    }

    private @Nullable String userOf(
            GatewayConfig config, TenantKey caller, Function<String, @Nullable String> clientHeaders) {
        Tenant tenant = config.tenants().get(caller.tenant());
        AuditLog trail = audit;
        if (tenant == null || tenant.userHeader() == null || trail == null) {
            return null;
        }
        String value = clientHeaders.apply(tenant.userHeader());
        if (value == null || value.isBlank()) {
            return null;
        }
        return trail.hmac(value.strip().getBytes(StandardCharsets.UTF_8));
    }

    private GatewayException refuse(Call call, byte[] requestBody, Decision.Deny denial) {
        metrics.refused(call.caller().tenant(), call.route(), denial.refusal().code());
        recordIntent(call, requestBody, denial, null, null);
        return GatewayException.refused(denial);
    }

    private void recordIntent(
            Call call,
            byte[] requestBody,
            Decision decision,
            @Nullable Money reservation,
            ChatRequest.@Nullable Forwarded sent) {
        countMonitoredRefusals(call);
        AuditLog trail = audit;
        if (trail == null) {
            return;
        }
        Route route = call.route();
        Map<String, Integer> redacted = call.redacted();
        Redactions redactions =
                sent == null || redacted.isEmpty() ? null : new Redactions(redacted, trail.hmac(sent.body()));
        Intent intent = new Intent(
                call.traceId(),
                clock.instant(),
                call.caller().tenant(),
                call.caller().id(),
                call.endpoint(),
                route.model(),
                route.providerName(),
                route.upstream(),
                call.admission().dataClass(),
                call.snapshot().loaded().version(),
                trail.hmac(requestBody),
                call.admission().steps(),
                decision,
                reservation,
                redactions,
                call.user());
        try {
            appendTraced(trail, intent);
        } catch (AuditUnavailableException e) {
            log.error("Refused request {} because its audit record could not be written", call.traceId(), e);
            throw GatewayException.auditUnavailable();
        }
    }

    private void recordOutcome(
            Call call,
            Outcome.Result result,
            @Nullable Integer status,
            Optional<Usage> usage,
            Money cost,
            Duration duration,
            Function<AuditLog, @Nullable String> responseHmac) {
        metrics.finished(call.caller().tenant(), call.route(), result, usage, cost, duration);
        AuditLog trail = audit;
        if (trail == null) {
            return;
        }
        AuditRecord outcome = new Outcome(
                call.traceId(),
                clock.instant(),
                result,
                status,
                usage.orElse(null),
                cost,
                duration,
                responseHmac.apply(trail));
        try {
            appendTraced(trail, outcome);
        } catch (AuditUnavailableException e) {
            log.error("The outcome of request {} could not be written to the audit trail", call.traceId(), e);
        }
    }

    private static boolean succeeded(int status) {
        return status >= 200 && status < 300;
    }

    private static Money costOf(Route route, ProviderResponse response, Optional<Usage> usage, Money worstCase) {
        if (!succeeded(response.status())) {
            return nothing(route);
        }
        if (usage.isEmpty()) {
            log.warn("Provider {} reported no token usage; charging the full reservation", route.providerName());
            return worstCase;
        }
        long webSearches = route.definition().offersWebSearch()
                ? UsageReader.webSearches(route.provider().format(), response.body())
                : 0;
        long reasoningTokens = UsageReader.reasoningTokens(route.provider().format(), response.body());
        long cacheWrite1hTokens =
                UsageReader.cacheWrite1hTokens(route.provider().format(), response.body());
        return route.definition().price().costOf(usage.get(), reasoningTokens, webSearches, cacheWrite1hTokens);
    }

    private static Money nothing(Route route) {
        return new Money(0, route.definition().price().currency());
    }

    private static boolean showsCosts(Call call) {
        Tenant tenant = call.snapshot().config().tenants().get(call.caller().tenant());
        return tenant != null && tenant.showCosts();
    }

    record Result(int status, String body, Map<String, String> headers) {}

    private record Sent(ProviderResponse response, Money charge) {}

    private record Budgeted(
            ChatRequest.Forwarded forwarded, @Nullable Reservation reservation, OptionalLong outputLimitedTo) {}

    private record Call(
            String traceId,
            Snapshot snapshot,
            TenantKey caller,
            RateLimiter.Permit permit,
            WireFormat endpoint,
            Route route,
            Admission admission,
            @Nullable Redactor redactor,
            @Nullable String user) {

        Call fallback(String traceId, Route route, Admission admission) {
            return new Call(traceId, snapshot, caller, permit, endpoint, route, admission, redactor, user);
        }

        Placeholders placeholders() {
            return redactor == null ? Placeholders.NONE : redactor.placeholders();
        }

        Map<String, Integer> redacted() {
            return redactor == null ? Map.of() : redactor.values();
        }
    }

    /** The config now running. After a reload it is the new one. */
    public GatewayConfig config() {
        return current.config();
    }

    /**
     * The version of the running config: a SHA-256 hex digest of the config file's bytes and the bundled price
     * catalog's version. The audit trail records it with every request.
     */
    public String configVersion() {
        return current.loaded().version();
    }

    /** The store that tracks each tenant's spend against its budget. */
    public BudgetStore budgetStore() {
        return budgets;
    }

    /** The directory the audit trail is written to, or empty if the audit trail is off. */
    public Optional<Path> auditDirectory() {
        Snapshot snapshot = current;
        return snapshot.config().audit() instanceof AuditSettings.Enabled enabled
                ? Optional.of(snapshot.loaded().resolve(enabled.directory()))
                : Optional.empty();
    }

    boolean auditHealthy() {
        return audit == null || audit.healthy();
    }

    /** Closes the audit trail. */
    @Override
    public void close() throws IOException {
        if (audit != null) {
            audit.close();
        }
    }

    /**
     * Reads the config file again and starts using it if it changed. When a tenant's budget is new or its period
     * changed, spend is recounted from the audit trail.
     *
     * @throws ReloadRejected if the file cannot be read or is invalid, or if the audit settings changed; the running
     *     config stays as it was
     */
    public synchronized Reload reload() {
        Snapshot before = current;
        LoadedConfig next;
        try {
            next = ConfigFile.read(before.loaded().path());
        } catch (IllegalStateException | UncheckedIOException e) {
            throw new ReloadRejected(ReloadRejected.INVALID_CONFIG, String.valueOf(e.getMessage()));
        }
        if (next.version().equals(before.loaded().version())) {
            return new Reload(next.version(), false);
        }
        return swap(before, accepted(before, next));
    }

    private Snapshot accepted(Snapshot before, LoadedConfig next) {
        if (!next.config().audit().equals(before.config().audit())) {
            throw new ReloadRejected(
                    ReloadRejected.RESTART_REQUIRED,
                    "The audit settings changed; restart Fennas to apply them. The running config is unchanged");
        }
        try {
            return new Snapshot(next, environment);
        } catch (IllegalStateException e) {
            throw new ReloadRejected(ReloadRejected.INVALID_CONFIG, String.valueOf(e.getMessage()));
        }
    }

    private void recountBudgets(Snapshot before, Snapshot after) {
        Map<String, Budget> recount = new TreeMap<>();
        after.config().tenants().forEach((name, tenant) -> {
            Budget budget = tenant.budget();
            Tenant old = before.config().tenants().get(name);
            Budget oldBudget = old == null ? null : old.budget();
            if (budget != null && (oldBudget == null || oldBudget.period() != budget.period())) {
                recount.put(name, budget);
            }
        });
        if (recount.isEmpty()) {
            return;
        }
        if (!(after.config().audit() instanceof AuditSettings.Enabled audit)) {
            recount.keySet()
                    .forEach(name -> log.warn(
                            "The budget of tenant {} changed period or is new, and its spend starts from zero because the audit trail is off",
                            name));
            return;
        }
        Path directory = after.loaded().resolve(audit.directory());
        try {
            recount.forEach((name, budget) -> budgets.recount(name, budget, () -> {
                try {
                    BudgetReplay.replay(directory, after.config(), budgets, Set.of(name));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }));
        } catch (UncheckedIOException e) {
            log.warn(
                    "Could not recount the spend of tenants {} from {}: {}",
                    recount.keySet(),
                    directory,
                    e.getMessage());
        }
    }

    private Reload swap(Snapshot before, Snapshot after) {
        recountBudgets(before, after);
        current = after;
        warnAboutMonitoredDataClasses(after.config());
        metrics.watch(after.config(), budgets, providerCalls);
        log.info(
                "Reloaded {}: config version {} replaces {}",
                after.loaded().path(),
                after.loaded().version(),
                before.loaded().version());
        return new Reload(after.loaded().version(), true);
    }

    public synchronized Reload edit(String expected, List<ConfigOperation> operations) {
        Prepared prepared = prepare(expected, operations);
        Snapshot after = prepared.after();
        if (after == null) {
            return new Reload(prepared.before().loaded().version(), false);
        }
        Path path = prepared.before().loaded().path();
        try {
            if (!store.replace(prepared.head().version(), after.loaded().version(), prepared.bytes())) {
                throw changedOnDisk(path);
            }
        } catch (IOException e) {
            throw new EditRejected(EditRejected.WRITE_FAILED, "Could not write " + path + ": " + e.getMessage());
        }
        return swap(prepared.before(), after);
    }

    public synchronized Preview preview(String expected, List<ConfigOperation> operations) {
        Prepared prepared = prepare(expected, operations);
        Snapshot after = prepared.after();
        String shownBefore = ConfigFile.shown(prepared.documentBefore());
        if (after == null) {
            return new Preview(prepared.before().loaded().version(), false, shownBefore, shownBefore);
        }
        return new Preview(after.loaded().version(), true, shownBefore, ConfigFile.shown(prepared.documentAfter()));
    }

    private Prepared prepare(String expected, List<ConfigOperation> operations) {
        Snapshot before = current;
        Path path = before.loaded().path();
        String running = before.loaded().version();
        ConfigStore.Head head;
        try {
            head = store.head();
        } catch (IOException e) {
            throw new EditRejected(EditRejected.WRITE_FAILED, "Could not read " + path + ": " + e.getMessage());
        }
        if (!expected.equals(running)) {
            throw new EditRejected(
                    EditRejected.CONFIG_CHANGED,
                    "The running config is version " + running.substring(0, 12)
                            + "…, which is not the version sent. Read it again");
        }
        if (!head.version().equals(running)) {
            throw changedOnDisk(path);
        }
        Map<String, Object> documentBefore = ConfigFile.document(head.bytes());
        Map<String, Object> documentAfter = ConfigFile.document(head.bytes());
        for (ConfigOperation operation : operations) {
            documentAfter = operation.change().apply(documentAfter);
        }
        byte[] nextBytes = ConfigFile.write(documentAfter);
        if (Arrays.equals(nextBytes, ConfigFile.write(documentBefore))) {
            return new Prepared(before, head, documentBefore, documentAfter, nextBytes, null);
        }
        LoadedConfig next;
        try {
            next = ConfigFile.parse(path, nextBytes);
        } catch (IllegalStateException e) {
            throw new ReloadRejected(ReloadRejected.INVALID_CONFIG, String.valueOf(e.getMessage()));
        }
        return new Prepared(before, head, documentBefore, documentAfter, nextBytes, accepted(before, next));
    }

    public synchronized void keepVersion() {
        Snapshot snapshot = current;
        try {
            ConfigStore.Head head = store.head();
            if (head.version().equals(snapshot.loaded().version())) {
                store.keep(head);
            }
        } catch (IOException e) {
            log.warn(
                    "Could not keep config version {} in {}: {}",
                    snapshot.loaded().version(),
                    FileConfigStore.history(snapshot.loaded().path()),
                    e.getMessage());
        }
    }

    private static EditRejected changedOnDisk(Path path) {
        return new EditRejected(
                EditRejected.CONFIG_CHANGED,
                path + " was changed and has not been reloaded. Reload it or put it back, then try again");
    }

    private static Map<String, String> resolveProviderKeys(
            GatewayConfig config, Function<String, @Nullable String> environment) {
        Map<String, String> resolved = new HashMap<>();
        for (Map.Entry<String, Provider> provider : config.providers().entrySet()) {
            SecretRef apiKey = provider.getValue().apiKey();
            if (apiKey != null) {
                resolved.put(provider.getKey(), apiKey.resolve(environment));
            }
        }
        return Map.copyOf(resolved);
    }

    /**
     * The result of a reload.
     *
     * @param version the version now running
     * @param changed whether the config changed
     */
    public record Reload(String version, boolean changed) {}

    /**
     * What an edit would do, without doing it.
     *
     * @param version the version the edit would produce
     * @param changed whether the config would change
     * @param before the file as it is, with key hashes and detector patterns hidden
     * @param after the file as the edit would write it, hidden the same way
     */
    public record Preview(String version, boolean changed, String before, String after) {}

    @SuppressWarnings("ArrayRecordComponent")
    private record Prepared(
            Snapshot before,
            ConfigStore.Head head,
            Map<String, Object> documentBefore,
            Map<String, Object> documentAfter,
            byte[] bytes,
            @Nullable Snapshot after) {}

    private record Snapshot(LoadedConfig loaded, KeyRing keys, Map<String, String> providerKeys) {

        Snapshot(LoadedConfig loaded, Function<String, @Nullable String> environment) {
            this(loaded, new KeyRing(loaded.config().keys()), resolveProviderKeys(loaded.config(), environment));
        }

        GatewayConfig config() {
            return loaded.config();
        }

        TenantKey authenticate(Optional<String> credential) {
            return credential.flatMap(keys::authenticate).orElseThrow(GatewayException::invalidApiKey);
        }
    }
}
