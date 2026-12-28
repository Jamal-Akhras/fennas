package io.github.jamalakhras.fennas.providers;

import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.money.Usage;
import java.util.Optional;
import java.util.OptionalLong;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.MissingNode;

public final class UsageReader {

    private UsageReader() {}

    public static Optional<Usage> read(WireFormat format, byte[] responseBody) {
        JsonNode usage = usage(responseBody);
        return switch (format) {
            case OPENAI -> openAi(usage);
            case ANTHROPIC -> anthropic(usage);
        };
    }

    public static long webSearches(WireFormat format, byte[] responseBody) {
        if (format != WireFormat.ANTHROPIC) {
            return 0;
        }
        return countOrZero(usage(responseBody).path("server_tool_use").path("web_search_requests"))
                .orElse(0);
    }

    public static long reasoningTokens(WireFormat format, byte[] responseBody) {
        return format == WireFormat.OPENAI ? reasoningTokens(usage(responseBody)) : 0;
    }

    public static long cacheWrite1hTokens(WireFormat format, byte[] responseBody) {
        return format == WireFormat.ANTHROPIC ? cacheWrite1hTokens(usage(responseBody)) : 0;
    }

    private static JsonNode usage(byte[] responseBody) {
        try {
            return ChatRequest.JSON.readTree(responseBody).path("usage");
        } catch (JacksonException e) {
            return MissingNode.getInstance();
        }
    }

    static long cacheWrite1hTokens(JsonNode usage) {
        return countOrZero(usage.path("cache_creation").path("ephemeral_1h_input_tokens"))
                .orElse(0);
    }

    static long reasoningTokens(JsonNode usage) {
        return countOrZero(usage.path("completion_tokens_details").path("reasoning_tokens"))
                .orElse(0);
    }

    static Optional<Usage> openAi(JsonNode usage) {
        OptionalLong prompt = count(usage.path("prompt_tokens"));
        OptionalLong completion = count(usage.path("completion_tokens"));
        OptionalLong cached = countOrZero(usage.path("prompt_tokens_details").path("cached_tokens"));
        if (prompt.isEmpty() || completion.isEmpty() || cached.isEmpty() || cached.getAsLong() > prompt.getAsLong()) {
            return Optional.empty();
        }
        return counts(prompt.getAsLong() - cached.getAsLong(), completion.getAsLong(), cached.getAsLong(), 0);
    }

    private static Optional<Usage> anthropic(JsonNode usage) {
        OptionalLong input = count(usage.path("input_tokens"));
        OptionalLong output = count(usage.path("output_tokens"));
        OptionalLong cacheRead = countOrZero(usage.path("cache_read_input_tokens"));
        OptionalLong cacheWrite = countOrZero(usage.path("cache_creation_input_tokens"));
        if (input.isEmpty() || output.isEmpty() || cacheRead.isEmpty() || cacheWrite.isEmpty()) {
            return Optional.empty();
        }
        return counts(input.getAsLong(), output.getAsLong(), cacheRead.getAsLong(), cacheWrite.getAsLong());
    }

    static Optional<Usage> counts(long input, long output, long cacheRead, long cacheWrite) {
        try {
            return Optional.of(new Usage(input, output, cacheRead, cacheWrite));
        } catch (ArithmeticException e) {
            return Optional.empty();
        }
    }

    private static OptionalLong count(JsonNode value) {
        long number = ChatRequest.wholeNumber(value);
        return number < 0 ? OptionalLong.empty() : OptionalLong.of(number);
    }

    private static OptionalLong countOrZero(JsonNode value) {
        return value.isMissingNode() || value.isNull() ? OptionalLong.of(0) : count(value);
    }
}
