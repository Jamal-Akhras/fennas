package io.github.jamalakhras.tollgate.client;

import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.http.HttpResponseFor;
import com.openai.errors.OpenAIServiceException;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * Builds the official OpenAI client for Tollgate: the base URL points at Tollgate's {@code /v1} routes and the tenant
 * key is the API key. The rest is the vendor's own client.
 *
 * <p>Nothing here reads OPENAI_API_KEY, so a vendor key is never sent to Tollgate by mistake.
 */
public final class TollgateOpenAI {

    private TollgateOpenAI() {}

    /**
     * Starts a client from the {@code TOLLGATE_BASE_URL} and {@code TOLLGATE_API_KEY} environment variables. An unset
     * or empty base URL becomes {@code http://localhost:8080}.
     *
     * @throws IllegalStateException if {@code TOLLGATE_API_KEY} is unset or empty
     */
    public static OpenAIOkHttpClient.Builder builder() {
        return create(System.getenv("TOLLGATE_BASE_URL"), System.getenv("TOLLGATE_API_KEY"));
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
                .baseUrl(Tollgate.baseUrl(baseUrl) + "/v1")
                .apiKey(Tollgate.apiKey(apiKey));
    }

    /**
     * Reads Tollgate's receipt from a response. Get the response with the vendor client's {@code withRawResponse()}.
     */
    public static Receipt receipt(HttpResponseFor<?> response) {
        return Receipt.of(name -> response.headers().values(name));
    }

    /**
     * Reads why Tollgate refused a call from the exception the vendor client threw. Empty if the error did not come
     * from Tollgate.
     */
    public static Optional<Refusal> refusal(OpenAIServiceException e) {
        return Refusal.of(name -> e.headers().values(name), e.statusCode(), e.getMessage());
    }
}
