package io.github.jamalakhras.fennas.client;

import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.http.HttpResponseFor;
import com.openai.errors.OpenAIServiceException;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Builds the official OpenAI client for Fennas: the base URL points at Fennas's {@code /v1} routes and the tenant key
 * is the API key. The rest is the vendor's own client.
 *
 * <p>Nothing here reads OPENAI_API_KEY, so a vendor key is never sent to Fennas by mistake.
 */
public final class FennasOpenAI {

    private FennasOpenAI() {}

    /**
     * Starts a client from the {@code FENNAS_BASE_URL} and {@code FENNAS_API_KEY} environment variables. An unset or
     * empty base URL becomes {@code http://localhost:8080}.
     *
     * @throws IllegalStateException if {@code FENNAS_API_KEY} is unset or empty
     */
    public static OpenAIOkHttpClient.Builder builder() {
        return create(System.getenv("FENNAS_BASE_URL"), System.getenv("FENNAS_API_KEY"));
    }

    /**
     * Starts a client for the given base URL and tenant key, without reading the environment. An empty base URL becomes
     * {@code http://localhost:8080}.
     *
     * @throws IllegalStateException if {@code apiKey} is empty
     */
    public static OpenAIOkHttpClient.Builder builder(String baseUrl, String apiKey) {
        return create(baseUrl, apiKey);
    }

    private static OpenAIOkHttpClient.Builder create(@Nullable String baseUrl, @Nullable String apiKey) {
        return OpenAIOkHttpClient.builder()
                .baseUrl(Fennas.baseUrl(baseUrl) + "/v1")
                .apiKey(Fennas.apiKey(apiKey));
    }

    /** Reads Fennas's receipt from a response. Get the response with the vendor client's {@code withRawResponse()}. */
    public static Receipt receipt(HttpResponseFor<?> response) {
        return Receipt.of(name -> response.headers().values(name));
    }

    /**
     * Reads why Fennas refused a call from the exception the vendor client threw. Empty if the error did not come from
     * Fennas.
     */
    public static Optional<Refusal> refusal(OpenAIServiceException e) {
        return Refusal.of(name -> e.headers().values(name), e.statusCode(), e.getMessage());
    }
}
