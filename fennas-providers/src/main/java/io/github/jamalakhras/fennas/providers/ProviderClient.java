package io.github.jamalakhras.fennas.providers;

import io.github.jamalakhras.fennas.core.config.Provider;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

public final class ProviderClient {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final String DEFAULT_ANTHROPIC_VERSION = "2023-06-01";

    private final HttpClient http;
    private final long maxResponseBytes;

    public ProviderClient(HttpClient http, long maxResponseBytes) {
        this.http = http;
        this.maxResponseBytes = maxResponseBytes;
    }

    public static HttpClient newHttpClient() {
        return HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public ProviderResponse send(
            Provider provider, @Nullable String apiKey, byte[] body, Function<String, @Nullable String> clientHeaders) {
        // Empty requests can be sent without the client ever subscribing.
        AtomicBoolean mayHaveSent = new AtomicBoolean(body.length == 0);
        HttpResponse<byte[]> response = exchange(
                provider.timeout(),
                request(provider, apiKey, body, clientHeaders, mayHaveSent),
                mayHaveSent,
                LimitedBody.handler(maxResponseBytes));
        return new ProviderResponse(
                response.statusCode(),
                response.body(),
                response.headers().firstValue("Content-Type").orElse(null),
                response.headers().firstValue("Retry-After").orElse(null));
    }

    public ProviderStream stream(
            Provider provider, @Nullable String apiKey, byte[] body, Function<String, @Nullable String> clientHeaders) {
        return stream(provider, apiKey, body, clientHeaders, provider.timeout());
    }

    /** The header wait shares the caller's remaining lifetime; the body retains the provider's idle timeout. */
    public ProviderStream stream(
            Provider provider,
            @Nullable String apiKey,
            byte[] body,
            Function<String, @Nullable String> clientHeaders,
            Duration remaining) {
        Duration wait = remaining.compareTo(provider.timeout()) < 0 ? remaining : provider.timeout();
        if (!wait.isPositive()) {
            throw timedOut(wait, true, null, new TimeoutException("Stream deadline expired before dispatch"));
        }
        Lines lines = new Lines(maxResponseBytes);
        AtomicBoolean mayHaveSent = new AtomicBoolean(body.length == 0);
        HttpResponse<Lines> response =
                exchange(wait, request(provider, apiKey, body, clientHeaders, mayHaveSent), mayHaveSent, info -> lines);
        return new ProviderStream(
                response.statusCode(),
                response.headers().firstValue("Retry-After").orElse(null),
                lines,
                provider.timeout());
    }

    private <T> HttpResponse<T> exchange(
            Duration timeout, HttpRequest request, AtomicBoolean mayHaveSent, HttpResponse.BodyHandler<T> handler) {
        AtomicReference<HttpResponse.@Nullable ResponseInfo> received = new AtomicReference<>();
        CompletableFuture<HttpResponse<T>> exchange = http.sendAsync(request, info -> {
            received.set(info);
            return handler.apply(info);
        });
        try {
            return exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            exchange.cancel(true);
            throw timedOut(timeout, false, received.get(), e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            HttpResponse.ResponseInfo observed = received.get();
            if (cause instanceof InvalidProviderResponseException invalid) {
                throw new InvalidProviderResponseException(invalid, observed == null ? null : observed.statusCode());
            }
            // A connection failure after the body publisher was used could belong to an internal retry.
            boolean notDispatched = observed == null && !mayHaveSent.get() && connectionFailure(cause);
            if (cause instanceof HttpTimeoutException) {
                throw timedOut(timeout, notDispatched, observed, cause);
            }
            String message = notDispatched
                    ? "The provider could not be reached"
                    : "The provider exchange ended without a complete response";
            throw new ProviderUnavailableException(message, false, notDispatched, observed, e);
        } catch (InterruptedException e) {
            exchange.cancel(true);
            Thread.currentThread().interrupt();
            throw new ProviderUnavailableException(
                    "Interrupted while waiting for the provider", false, false, received.get(), e);
        }
    }

    private static boolean connectionFailure(@Nullable Throwable cause) {
        return cause instanceof ConnectException
                || cause instanceof UnknownHostException
                || cause instanceof UnresolvedAddressException
                || cause instanceof HttpConnectTimeoutException;
    }

    private static HttpRequest request(
            Provider provider,
            @Nullable String apiKey,
            byte[] body,
            Function<String, @Nullable String> clientHeaders,
            AtomicBoolean mayHaveSent) {
        HttpRequest.BodyPublisher publisher = HttpRequest.BodyPublishers.ofByteArray(body);
        Flow.Publisher<ByteBuffer> tracked = subscriber -> {
            mayHaveSent.set(true);
            publisher.subscribe(subscriber);
        };
        HttpRequest.Builder request = HttpRequest.newBuilder(provider.endpoint(path(provider)))
                .timeout(provider.timeout())
                .header("Content-Type", "application/json")
                .POST(
                        body.length == 0
                                ? publisher
                                : HttpRequest.BodyPublishers.fromPublisher(tracked, publisher.contentLength()));
        if ("http".equals(provider.baseUrl().getScheme())) {
            request.version(HttpClient.Version.HTTP_1_1);
        }
        switch (provider.format()) {
            case OPENAI -> {
                if (apiKey != null) {
                    request.header("Authorization", "Bearer " + apiKey);
                }
            }
            case ANTHROPIC -> {
                if (apiKey != null) {
                    request.header("x-api-key", apiKey);
                }
                String version = clientHeaders.apply("anthropic-version");
                request.header("anthropic-version", version == null ? DEFAULT_ANTHROPIC_VERSION : version);
                String beta = clientHeaders.apply("anthropic-beta");
                if (beta != null) {
                    request.header("anthropic-beta", beta);
                }
            }
        }
        return request.build();
    }

    static ProviderUnavailableException timedOut(Duration timeout, Throwable cause) {
        return timedOut(timeout, false, null, cause);
    }

    private static ProviderUnavailableException timedOut(
            Duration timeout, boolean notDispatched, HttpResponse.@Nullable ResponseInfo response, Throwable cause) {
        return new ProviderUnavailableException(
                "The provider did not answer within " + timeout, true, notDispatched, response, cause);
    }

    private static String path(Provider provider) {
        return switch (provider.format()) {
            case OPENAI -> "/chat/completions";
            case ANTHROPIC -> "/v1/messages";
        };
    }
}
