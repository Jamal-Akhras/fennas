package io.github.jamalakhras.fennas.providers;

import io.github.jamalakhras.fennas.core.config.OutputTokens;
import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.policy.RequestFeatures;
import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

public final class ChatRequest {

    static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private static final String MAX_TOKENS = "max_tokens";
    private static final long MAX_CHOICES = 128;
    private static final List<String> OPENAI_OUTPUT_FIELDS = List.of(MAX_TOKENS, "max_completion_tokens");

    private final ObjectNode body;
    private final String model;
    private final @Nullable FixedMatch fixedMatch;
    private final List<Covering> coverings;
    private final Map<String, AttachmentField> coveredFields;

    private ChatRequest(
            ObjectNode body,
            String model,
            @Nullable FixedMatch fixedMatch,
            List<Covering> coverings,
            Map<String, AttachmentField> coveredFields) {
        this.body = body;
        this.model = model;
        this.fixedMatch = fixedMatch;
        this.coverings = coverings;
        this.coveredFields = coveredFields;
    }

    public static ChatRequest parse(byte[] json) {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (JacksonException e) {
            throw new InvalidRequestException("The request body is not valid JSON", null);
        }
        if (!(root instanceof ObjectNode object)) {
            throw new InvalidRequestException("The request body must be a JSON object", null);
        }
        JsonNode model = object.path("model");
        if (!model.isString() || model.stringValue().isBlank()) {
            throw new InvalidRequestException("'model' is required and must be a string", "model");
        }
        JsonNode stream = object.path("stream");
        if (!stream.isMissingNode() && !stream.isNull() && !stream.isBoolean()) {
            throw new InvalidRequestException("'stream' must be true or false", "stream");
        }
        return new ChatRequest(object, model.stringValue(), null, List.of(), Map.of());
    }

    public String model() {
        return model;
    }

    public ChatRequest redacted(WireFormat format, Redactor redactor) {
        ObjectNode copy = body.deepCopy();
        FixedMatch match = RequestRedaction.apply(format, copy, redactor, null, null, new ArrayList<>(), Map.of());
        return new ChatRequest(copy, model, match, List.of(), Map.of());
    }

    public ChatRequest redacted(WireFormat format, Redactor redactor, Map<String, AttachmentText> readings) {
        ObjectNode copy = body.deepCopy();
        List<Covering> covered = new ArrayList<>();
        Map<String, AttachmentField> fields = new LinkedHashMap<>();
        FixedMatch match = RequestRedaction.apply(format, copy, redactor, null, readings, covered, fields);
        return new ChatRequest(copy, model, match, List.copyOf(covered), Map.copyOf(fields));
    }

    public List<Attachment> attachments(WireFormat format) {
        List<Attachment> found = new ArrayList<>();
        RequestRedaction.apply(
                format, body.deepCopy(), new Redactor(Set.of(), Set.of()), found, null, new ArrayList<>(), Map.of());
        return found;
    }

    public List<Covering> coverings() {
        return coverings;
    }

    public ChatRequest withAttachments(List<Attachment> attachments) {
        if (!coveredFields.isEmpty()
                && (attachments.size() != coveredFields.size()
                        || !Set.copyOf(attachments.stream()
                                        .map(Attachment::path)
                                        .toList())
                                .equals(coveredFields.keySet()))) {
            throw new IllegalArgumentException("A replacement is required for every covered attachment");
        }
        ObjectNode copy = body.deepCopy();
        for (Attachment attachment : attachments) {
            JsonNode part = copy.at(pointer(attachment.path()));
            AttachmentField field = coveredFields.get(attachment.path());
            if (field == null) {
                field = AttachmentField.of(part);
            }
            if (field == null) {
                throw new IllegalArgumentException("There is no attachment at " + attachment.path());
            }
            field.replace(part, attachment);
        }
        return new ChatRequest(copy, model, fixedMatch, coverings, coveredFields);
    }

    static String pointer(String path) {
        return "/" + path.replace("[", "/").replace("]", "").replace(".", "/");
    }

    public Optional<FixedMatch> fixedMatch() {
        return Optional.ofNullable(fixedMatch);
    }

    public RequestFeatures review(WireFormat format, @Nullable String betas, List<String> extraFields) {
        return RequestReview.of(format, body, betas, extraFields);
    }

    public boolean isStreaming() {
        return body.path("stream").asBoolean(false);
    }

    public boolean wantsStreamUsage() {
        JsonNode include = body.path("stream_options").path("include_usage");
        return include.isBoolean() && include.booleanValue();
    }

    public Forwarded forward(
            String upstreamModel,
            WireFormat format,
            @Nullable OutputTokens limit,
            long maxWebSearches,
            boolean fillOutputCap) {
        Map<String, Long> outputFields = limitedOutputFields(format, limit, fillOutputCap);
        ObjectNode forwarded = body.objectNode().setAll(body).put("model", upstreamModel);
        outputFields.forEach(forwarded::put);
        if (format == WireFormat.OPENAI && isStreaming()) {
            ObjectNode options =
                    body.path("stream_options") instanceof ObjectNode given ? given.deepCopy() : forwarded.objectNode();
            forwarded.set("stream_options", options.put("include_usage", true));
        }
        long webSearches = format == WireFormat.ANTHROPIC ? limitWebSearches(forwarded, maxWebSearches) : 0;
        OptionalLong maxOutputTokens =
                outputFields.values().stream().mapToLong(Long::longValue).max();
        long choices = format == WireFormat.OPENAI ? choices() : 1;
        return new Forwarded(
                JSON.writeValueAsBytes(forwarded),
                maxOutputTokens,
                webSearches,
                choices,
                RequestReview.inlineImages(format, body));
    }

    public long thinkingBudget() {
        JsonNode budget = body.path("thinking").path("budget_tokens");
        return Math.max(wholeNumber(budget), 0);
    }

    static boolean mapStrings(JsonNode node, UnaryOperator<String> change) {
        boolean changed = false;
        if (node instanceof ObjectNode object) {
            for (String name : new ArrayList<>(object.propertyNames())) {
                JsonNode value = object.path(name);
                if (value.isString()) {
                    String replaced = change.apply(value.stringValue());
                    changed |= !replaced.equals(value.stringValue());
                    object.put(name, replaced);
                } else {
                    changed |= mapStrings(value, change);
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                JsonNode value = array.get(i);
                if (value.isString()) {
                    String replaced = change.apply(value.stringValue());
                    changed |= !replaced.equals(value.stringValue());
                    array.set(i, array.stringNode(replaced));
                } else {
                    changed |= mapStrings(value, change);
                }
            }
        }
        return changed;
    }

    static long wholeNumber(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0 ? value.longValue() : -1;
    }

    private long choices() {
        JsonNode n = body.path("n");
        if (n.isMissingNode() || n.isNull()) {
            return 1;
        }
        long choices = wholeNumber(n);
        if (choices < 1 || choices > MAX_CHOICES) {
            throw new InvalidRequestException("'n' must be a whole number from 1 to " + MAX_CHOICES, "n");
        }
        return choices;
    }

    private long limitWebSearches(ObjectNode forwarded, long maxWebSearches) {
        JsonNode tools = body.path("tools");
        if (!tools.isArray()) {
            return 0;
        }
        long webSearches = 0;
        ArrayNode limited = forwarded.putArray("tools");
        for (JsonNode tool : tools) {
            JsonNode copy = tool.deepCopy();
            if (copy instanceof ObjectNode search && RequestReview.isWebSearch(search)) {
                JsonNode requested = search.path("max_uses");
                long uses = requested.isIntegralNumber() && requested.canConvertToLong() && requested.longValue() > 0
                        ? Math.min(requested.longValue(), maxWebSearches)
                        : maxWebSearches;
                search.put("max_uses", uses);
                webSearches = Math.addExact(webSearches, uses);
            }
            limited.add(copy);
        }
        return webSearches;
    }

    private Map<String, Long> limitedOutputFields(
            WireFormat format, @Nullable OutputTokens limit, boolean fillOutputCap) {
        List<String> fields = format == WireFormat.ANTHROPIC ? List.of(MAX_TOKENS) : OPENAI_OUTPUT_FIELDS;
        Map<String, Long> limited = new LinkedHashMap<>();
        for (String field : fields) {
            JsonNode value = body.path(field);
            if (value.isMissingNode() || value.isNull()) {
                continue;
            }
            long tokens = wholeNumber(value);
            if (tokens < 1) {
                throw new InvalidRequestException("'" + field + "' must be a positive whole number", field);
            }
            limited.put(field, limit == null ? tokens : limit.limit(tokens));
        }
        if (limited.isEmpty() && limit != null && fillOutputCap) {
            limited.put(MAX_TOKENS, limit.defaultTokens());
        }
        return limited;
    }

    public record Covering(Attachment attachment, List<Cover> covers) {

        public Covering {
            covers = List.copyOf(covers);
        }
    }

    public record FixedMatch(String path, Detector detector, Kind kind) {

        public enum Kind {
            VALUE,
            KEY,
            IMAGE,
            PDF
        }
    }

    public static final class Forwarded {

        private final byte[] body;
        private final OptionalLong maxOutputTokens;
        private final long webSearches;
        private final long choices;
        private final long inlineImages;

        private Forwarded(
                byte[] body, OptionalLong maxOutputTokens, long webSearches, long choices, long inlineImages) {
            this.body = body;
            this.maxOutputTokens = maxOutputTokens;
            this.webSearches = webSearches;
            this.choices = choices;
            this.inlineImages = inlineImages;
        }

        public byte[] body() {
            return body.clone();
        }

        public int size() {
            return body.length;
        }

        public OptionalLong maxOutputTokens() {
            return maxOutputTokens;
        }

        public long webSearches() {
            return webSearches;
        }

        public long choices() {
            return choices;
        }

        public long inlineImages() {
            return inlineImages;
        }
    }
}
