package io.github.jamalakhras.fennas.providers;

import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.money.Usage;
import io.github.jamalakhras.fennas.core.redact.Placeholders;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

public final class StreamRewriter {

    private static final String DATA = "data:";
    private static final String DONE = "[DONE]";

    private final WireFormat format;
    private final String model;
    private final boolean relayUsage;
    private final @Nullable AnswerRestorer restorer;
    private @Nullable Usage usage;
    private long input = -1;
    private long output = -1;
    private long preliminaryOutput = -1;
    private long cacheRead;
    private long cacheWrite;
    private long cacheWrite1h;
    private long webSearches;
    private long reasoningTokens;
    private boolean completed;

    public StreamRewriter(WireFormat format, String model, boolean relayUsage, Placeholders placeholders) {
        this.format = format;
        this.model = model;
        this.relayUsage = relayUsage;
        this.restorer = placeholders.isEmpty() ? null : new AnswerRestorer(placeholders, true);
    }

    public Optional<byte[]> rewrite(List<String> event) {
        StringBuilder before = new StringBuilder();
        StringBuilder out = new StringBuilder();
        StringBuilder dataFields = new StringBuilder();
        for (String line : event) {
            if (line.startsWith(DATA)) {
                String value = line.substring(DATA.length());
                dataFields
                        .append(value.startsWith(" ") ? value.substring(1) : value)
                        .append('\n');
            }
        }
        boolean relay = true;
        boolean written = false;
        for (String line : event) {
            if (!line.startsWith(DATA)) {
                out.append(line).append('\n');
                continue;
            }
            if (written) {
                continue;
            }
            written = true;
            String payload = dataFields.toString().strip();
            if (payload.equals(DONE)) {
                completed = format == WireFormat.OPENAI;
                ended(before);
                out.append(line).append('\n');
                continue;
            }
            ObjectNode data = object(payload);
            if (data.has("error")) {
                throw new InvalidProviderResponseException("The provider reported an error during the stream");
            }
            relay &= read(data);
            if (data.has("model")) {
                data.put("model", model);
            }
            restore(data, before);
            out.append(DATA)
                    .append(' ')
                    .append(ChatRequest.JSON.writeValueAsString(data))
                    .append('\n');
        }
        if (relay) {
            before.append(out).append('\n');
        }
        return bytes(before);
    }

    public Optional<byte[]> finish() {
        StringBuilder rest = new StringBuilder();
        ended(rest);
        return bytes(rest);
    }

    /** Rejects EOF before the provider's terminal event, even if preliminary usage was received. */
    public void requireComplete() {
        if (!completed) {
            throw new InvalidProviderResponseException("The provider's stream ended before its terminal event");
        }
    }

    private void restore(ObjectNode data, StringBuilder before) {
        if (restorer == null) {
            return;
        }
        switch (format) {
            case OPENAI -> restorer.openAiChunk(data);
            case ANTHROPIC -> restorer.anthropicEvent(data).forEach(delta -> event(before, delta));
        }
    }

    private void ended(StringBuilder before) {
        if (restorer == null) {
            return;
        }
        switch (format) {
            case OPENAI -> restorer.openAiEnd().forEach(chunk -> event(before, chunk));
            case ANTHROPIC -> restorer.anthropicEnd().forEach(delta -> event(before, delta));
        }
    }

    private void event(StringBuilder out, ObjectNode data) {
        if (format == WireFormat.ANTHROPIC) {
            out.append("event: ").append(data.path("type").asString("")).append('\n');
        }
        out.append(DATA)
                .append(' ')
                .append(ChatRequest.JSON.writeValueAsString(data))
                .append("\n\n");
    }

    private static Optional<byte[]> bytes(StringBuilder text) {
        return text.isEmpty() ? Optional.empty() : Optional.of(text.toString().getBytes(StandardCharsets.UTF_8));
    }

    public Optional<Usage> usage() {
        if (format == WireFormat.ANTHROPIC && input >= 0) {
            // Callers may inspect provisional usage mid-stream; settlement after stop requires final evidence.
            long reported = output >= 0 || completed ? output : preliminaryOutput;
            if (reported >= 0) {
                return UsageReader.counts(input, reported, cacheRead, cacheWrite);
            }
        }
        return Optional.ofNullable(usage);
    }

    public long webSearches() {
        return webSearches;
    }

    public long reasoningTokens() {
        return reasoningTokens;
    }

    public long cacheWrite1hTokens() {
        return cacheWrite1h;
    }

    private boolean read(ObjectNode data) {
        return switch (format) {
            case OPENAI -> {
                JsonNode reported = data.path("usage");
                if (!reported.isObject()) {
                    yield true;
                }
                UsageReader.openAi(reported).ifPresent(found -> usage = found);
                reasoningTokens = UsageReader.reasoningTokens(reported);
                JsonNode choices = data.path("choices");
                yield relayUsage || !choices.isArray() || !choices.isEmpty();
            }
            case ANTHROPIC -> {
                String type = data.path("type").asString("");
                if (type.equals("message_stop")) {
                    completed = true;
                }
                if (type.equals("message_start") && data.path("message") instanceof ObjectNode message) {
                    if (message.has("model")) {
                        message.put("model", model);
                    }
                    anthropic(message.path("usage"), false);
                } else if (type.equals("message_delta")) {
                    anthropic(data.path("usage"), true);
                }
                yield true;
            }
        };
    }

    private void anthropic(JsonNode reported, boolean finalUsage) {
        input = Math.max(input, ChatRequest.wholeNumber(reported.path("input_tokens")));
        if (finalUsage && reported.has("output_tokens")) {
            output = ChatRequest.wholeNumber(reported.path("output_tokens"));
        } else if (!finalUsage) {
            preliminaryOutput = ChatRequest.wholeNumber(reported.path("output_tokens"));
        }
        cacheRead = Math.max(cacheRead, ChatRequest.wholeNumber(reported.path("cache_read_input_tokens")));
        cacheWrite = Math.max(cacheWrite, ChatRequest.wholeNumber(reported.path("cache_creation_input_tokens")));
        cacheWrite1h = Math.max(cacheWrite1h, UsageReader.cacheWrite1hTokens(reported));
        webSearches = Math.max(
                webSearches,
                ChatRequest.wholeNumber(reported.path("server_tool_use").path("web_search_requests")));
    }

    private static ObjectNode object(String payload) {
        try {
            if (ChatRequest.JSON.readTree(payload) instanceof ObjectNode object) {
                return object;
            }
        } catch (JacksonException e) {
            throw new InvalidProviderResponseException("The provider sent an event that is not JSON");
        }
        throw new InvalidProviderResponseException("The provider sent an event that is not a JSON object");
    }
}
