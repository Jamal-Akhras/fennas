package io.github.jamalakhras.fennas.providers;

import io.github.jamalakhras.fennas.core.config.WireFormat;
import io.github.jamalakhras.fennas.core.redact.Attachment;
import io.github.jamalakhras.fennas.core.redact.AttachmentText;
import io.github.jamalakhras.fennas.core.redact.Cover;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.core.redact.Redactor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

final class RequestRedaction {

    private static final Set<String> MACHINE_KEYS = Set.of(
            "model", "type", "role", "id", "tool_call_id", "tool_use_id", "media_type", "file_id", "encrypted_index");
    private static final List<String> OPENAI_FIRST =
            List.of("user", "safety_identifier", "prompt_cache_key", "tools", "response_format", "messages", "stop");
    private static final List<String> ANTHROPIC_FIRST =
            List.of("metadata", "tools", "output_config", "system", "safeguards", "messages", "stop_sequences");
    private static final Set<String> SCHEMA_DATA = Set.of("enum", "const", "default", "examples");
    private static final Set<String> SCHEMA_MAPS =
            Set.of("properties", "patternProperties", "$defs", "definitions", "dependentSchemas");

    private final Redactor redactor;
    private final @Nullable List<Attachment> collected;
    private final @Nullable Map<String, AttachmentText> readings;
    private final List<ChatRequest.Covering> coverings;
    private final Map<String, AttachmentField> coveredFields;
    private ChatRequest.@Nullable FixedMatch found;

    private RequestRedaction(
            Redactor redactor,
            @Nullable List<Attachment> collected,
            @Nullable Map<String, AttachmentText> readings,
            List<ChatRequest.Covering> coverings,
            Map<String, AttachmentField> coveredFields) {
        this.redactor = redactor;
        this.collected = collected;
        this.readings = readings;
        this.coverings = coverings;
        this.coveredFields = coveredFields;
    }

    static ChatRequest.@Nullable FixedMatch apply(
            WireFormat format,
            ObjectNode body,
            Redactor redactor,
            @Nullable List<Attachment> collected,
            @Nullable Map<String, AttachmentText> readings,
            List<ChatRequest.Covering> coverings,
            Map<String, AttachmentField> coveredFields) {
        RequestRedaction redaction = new RequestRedaction(redactor, collected, readings, coverings, coveredFields);
        switch (format) {
            case OPENAI -> redaction.openAi(body);
            case ANTHROPIC -> redaction.anthropic(body);
        }
        return redaction.found;
    }

    private void openAi(ObjectNode body) {
        for (String key : ordered(body, OPENAI_FIRST)) {
            Place at = new Place(null, key);
            JsonNode value = body.path(key);
            switch (key) {
                case "user", "safety_identifier", "prompt_cache_key" -> text(body, key, at);
                case "tools" -> each(value, at, this::openAiTool);
                case "response_format" -> shape(value, at, Map.of("json_schema", this::responseSchema));
                case "messages" -> each(value, at, this::openAiMessage);
                case "stop" -> strings(body, key, at);
                default -> other(body, key, at);
            }
        }
    }

    private void openAiMessage(ObjectNode message, Place place) {
        for (String key : names(message)) {
            Place at = place.key(key);
            JsonNode value = message.path(key);
            switch (key) {
                case "content" -> {
                    if (value instanceof ArrayNode parts) {
                        openAiParts(parts, at);
                    } else {
                        text(message, key, at);
                    }
                }
                case "refusal", "reasoning_content", "reasoning" -> text(message, key, at);
                case "tool_calls" -> each(value, at, this::openAiCall);
                case "function_call" -> shape(value, at, Map.of("arguments", this::json));
                default -> other(message, key, at);
            }
        }
    }

    private void openAiCall(ObjectNode call, Place place) {
        for (String key : names(call)) {
            Place at = place.key(key);
            JsonNode value = call.path(key);
            switch (key) {
                case "function" -> shape(value, at, Map.of("arguments", this::json));
                case "custom" -> shape(value, at, Map.of("input", this::text));
                default -> other(call, key, at);
            }
        }
    }

    private void openAiTool(ObjectNode tool, Place place) {
        for (String key : names(tool)) {
            Place at = place.key(key);
            JsonNode value = tool.path(key);
            switch (key) {
                case "function" -> shape(value, at, Map.of("description", this::text, "parameters", this::schemaValue));
                case "custom" -> shape(value, at, Map.of("description", this::text));
                default -> other(tool, key, at);
            }
        }
    }

    private void responseSchema(ObjectNode format, String key, Place place) {
        shape(format.path(key), place, Map.of("description", this::text, "schema", this::schemaValue));
    }

    private void openAiParts(ArrayNode parts, Place place) {
        walkWithRuns(parts, place, this::openAiPart);
    }

    private void openAiPart(ObjectNode part, Place place) {
        String type = part.path("type").asString("");
        for (String key : names(part)) {
            Place at = place.key(key);
            JsonNode value = part.path(key);
            switch (type + "." + key) {
                case "text.text" -> {
                    if (!value.isString()) {
                        fixed(value, at);
                    }
                }
                case "refusal.refusal" -> text(part, key, at);
                case "image_url.image_url" ->
                    shape(value, at, Map.of("url", (object, name, where) -> imageUrl(object, name, place)));
                case "file.file" ->
                    shape(
                            value,
                            at,
                            Map.of(
                                    "file_data",
                                    (object, name, where) -> fileData(object, name, place),
                                    "filename",
                                    this::text));
                default -> other(part, key, at);
            }
        }
    }

    private void anthropic(ObjectNode body) {
        for (String key : ordered(body, ANTHROPIC_FIRST)) {
            Place at = new Place(null, key);
            JsonNode value = body.path(key);
            switch (key) {
                case "system" -> {
                    if (value instanceof ArrayNode system) {
                        blocks(system, at);
                    } else {
                        text(body, key, at);
                    }
                }
                case "safeguards" -> ChatRequest.mapStrings(value, redactor::redact);
                case "metadata" -> shape(value, at, Map.of("user_id", this::text));
                case "tools" -> each(value, at, this::anthropicTool);
                case "output_config" -> shape(value, at, Map.of("format", this::outputFormat));
                case "stop_sequences" -> strings(body, key, at);
                case "messages" -> each(value, at, this::anthropicMessage);
                default -> other(body, key, at);
            }
        }
    }

    private void anthropicTool(ObjectNode tool, Place place) {
        shape(tool, place, Map.of("description", this::text, "input_schema", this::schemaValue));
    }

    private void outputFormat(ObjectNode config, String key, Place place) {
        shape(config.path(key), place, Map.of("schema", this::schemaValue));
    }

    private void anthropicMessage(ObjectNode message, Place place) {
        for (String key : names(message)) {
            Place at = place.key(key);
            if (key.equals("content") && message.path(key) instanceof ArrayNode content) {
                blocks(content, at);
            } else if (key.equals("content")) {
                text(message, key, at);
            } else {
                other(message, key, at);
            }
        }
    }

    private void blocks(ArrayNode blocks, Place place) {
        walkWithRuns(blocks, place, this::block);
    }

    private void walkWithRuns(ArrayNode elements, Place place, BiConsumer<ObjectNode, Place> walk) {
        List<ObjectNode> run = new ArrayList<>();
        for (int i = 0; i < elements.size(); i++) {
            JsonNode element = elements.get(i);
            if (element instanceof ObjectNode part && isTextPart(part)) {
                run.add(part);
            } else {
                redactRun(run);
            }
            if (element instanceof ObjectNode part) {
                walk.accept(part, place.index(i));
            } else {
                fixed(element, place.index(i));
            }
        }
        redactRun(run);
    }

    private static boolean isTextPart(ObjectNode part) {
        return part.path("type").asString("").equals("text")
                && part.path("text").isString();
    }

    private void redactRun(List<ObjectNode> run) {
        if (run.isEmpty()) {
            return;
        }
        List<String> redacted = redactor.redact(
                run.stream().map(part -> part.path("text").stringValue()).toList());
        for (int i = 0; i < run.size(); i++) {
            run.get(i).put("text", redacted.get(i));
        }
        run.clear();
    }

    private void block(ObjectNode block, Place place) {
        String type = block.path("type").asString("");
        if (type.equals("thinking") || type.equals("redacted_thinking")) {
            return;
        }
        for (String key : names(block)) {
            Place at = place.key(key);
            JsonNode value = block.path(key);
            switch (type + "." + key) {
                case "text.text" -> {
                    if (!value.isString()) {
                        fixed(value, at);
                    }
                }
                case "text.citations" -> each(value, at, this::citation);
                case "document.title", "document.context" -> text(block, key, at);
                case "tool_addition.tool" -> shape(value, at, Map.of("definition", this::toolDefinition));
                case "tool_use.input" -> {
                    if (value.isContainer()) {
                        keys(value, at);
                        ChatRequest.mapStrings(value, redactor::redact);
                    } else {
                        fixed(value, at);
                    }
                }
                case "tool_result.content" -> {
                    if (value instanceof ArrayNode content) {
                        blocks(content, at);
                    } else {
                        text(block, key, at);
                    }
                }
                case "document.source", "image.source" -> {
                    if (value instanceof ObjectNode source) {
                        source(source, at, place);
                    } else {
                        fixed(value, at);
                    }
                }
                default -> other(block, key, at);
            }
        }
    }

    private void source(ObjectNode source, Place place, Place block) {
        String type = source.path("type").asString("");
        for (String key : names(source)) {
            Place at = place.key(key);
            switch (type + "." + key) {
                case "base64.data" -> base64(source, block);
                case "url.url" -> {}
                case "text.data" -> text(source, key, at);
                case "content.content" -> {
                    if (source.path(key) instanceof ArrayNode content) {
                        blocks(content, at);
                    } else {
                        text(source, key, at);
                    }
                }
                default -> other(source, key, at);
            }
        }
    }

    private void citation(ObjectNode citation, Place place) {
        shape(citation, place, Map.of("cited_text", this::text, "document_title", this::text));
    }

    private void toolDefinition(ObjectNode tool, String key, Place place) {
        if (tool.path(key) instanceof ObjectNode definition) {
            anthropicTool(definition, place);
        } else {
            fixed(tool.path(key), place);
        }
    }

    private void schemaValue(ObjectNode node, String key, Place place) {
        schema(node.path(key), place);
    }

    private void schema(JsonNode node, Place place) {
        if (node instanceof ObjectNode object) {
            for (String key : names(object)) {
                Place at = place.key(key);
                JsonNode value = object.path(key);
                if (key.equals("description")) {
                    text(object, key, at);
                } else if (SCHEMA_DATA.contains(key)) {
                    data(object, key);
                } else if (SCHEMA_MAPS.contains(key) && value instanceof ObjectNode entries) {
                    for (String name : names(entries)) {
                        check(name, at, ChatRequest.FixedMatch.Kind.KEY);
                        schema(entries.path(name), at.key(name));
                    }
                } else if (value.isContainer()) {
                    schema(value, at);
                } else {
                    other(object, key, at);
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                schema(array.get(i), place.index(i));
            }
        } else {
            fixed(node, place);
        }
    }

    private void data(ObjectNode node, String key) {
        JsonNode value = node.path(key);
        if (value.isString()) {
            node.put(key, redactor.redact(value.stringValue()));
        } else if (value.isContainer()) {
            ChatRequest.mapStrings(value, redactor::redact);
        }
    }

    private void strings(ObjectNode node, String key, Place place) {
        if (node.path(key) instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                if (array.get(i).isString()) {
                    array.set(i, array.stringNode(redactor.redact(array.get(i).stringValue())));
                } else {
                    fixed(array.get(i), place.index(i));
                }
            }
        } else {
            text(node, key, place);
        }
    }

    private void shape(JsonNode value, Place place, Map<String, KeyWalk> walks) {
        if (!(value instanceof ObjectNode object)) {
            fixed(value, place);
            return;
        }
        for (String key : names(object)) {
            walks.getOrDefault(key, this::other).walk(object, key, place.key(key));
        }
    }

    private void imageUrl(ObjectNode node, String key, Place part) {
        if (node.path(key).isString() && node.path(key).stringValue().startsWith("data:")) {
            dataUrl(node.path(key).stringValue(), part, AttachmentField.IMAGE_URL);
        }
    }

    private void fileData(ObjectNode node, String key, Place part) {
        if (!node.path(key).isString()) {
            return;
        }
        String data = node.path(key).stringValue();
        if (data.startsWith("data:")) {
            dataUrl(data, part, AttachmentField.FILE_DATA);
        } else {
            inline(part, AttachmentField.FILE_DATA, "application/pdf", data);
        }
    }

    private void base64(ObjectNode source, Place part) {
        inline(
                part,
                AttachmentField.SOURCE_DATA,
                source.path("media_type").asString(""),
                source.path("data").asString(""));
    }

    private void dataUrl(String url, Place part, AttachmentField field) {
        int comma = url.indexOf(',');
        String header = comma < 0 ? url.substring(5) : url.substring(5, comma);
        String data = comma < 0 ? "" : url.substring(comma + 1);
        String lower = header.toLowerCase(Locale.ROOT);
        boolean base64 = lower.endsWith(";base64");
        inline(part, field, base64 ? lower.substring(0, lower.length() - 7) : header, data);
    }

    private void inline(Place part, AttachmentField field, String mediaType, String data) {
        String path = part.toString();
        Attachment attachment = new Attachment(path, mediaType, data);
        if (collected != null) {
            collected.add(attachment);
        }
        if (readings == null) {
            return;
        }
        AttachmentText reading = readings.get(path);
        if (reading == null) {
            throw new IllegalStateException("Fennas did not read the attachment at " + path);
        }
        if (attachment.kind().equals("PDF")) {
            for (List<String> candidate : reading.candidates()) {
                check(String.join("", candidate), part, ChatRequest.FixedMatch.Kind.PDF);
            }
        } else if (found == null) {
            cover(attachment, reading, part, field);
        }
    }

    private void cover(Attachment attachment, AttachmentText reading, Place part, AttachmentField field) {
        for (List<String> candidate : reading.candidates()) {
            Optional<Detector> refused = redactor.refuses(String.join("", candidate));
            if (refused.isPresent()) {
                found = new ChatRequest.FixedMatch(part.toString(), refused.get(), ChatRequest.FixedMatch.Kind.IMAGE);
                return;
            }
        }
        List<Candidate> all = new ArrayList<>();
        for (int i = 0; i < reading.candidates().size(); i++) {
            for (Redactor.Match match : redactor.matches(reading.candidates().get(i))) {
                all.add(new Candidate(i, match));
            }
        }
        List<Candidate> chosen = all.stream()
                .filter(candidate -> !glued(candidate.match(), all, reading.words()))
                .sorted(Comparator.comparingInt((Candidate c) -> c.match().first())
                        .thenComparing(c -> c.match().last(), Comparator.reverseOrder())
                        .thenComparingInt(Candidate::index))
                .toList();
        boolean[] held = new boolean[reading.words().size()];
        List<Redactor.Match> kept = new ArrayList<>();
        for (Candidate candidate : chosen) {
            Redactor.Match match = candidate.match();
            if (IntStream.rangeClosed(match.first(), match.last()).noneMatch(i -> held[i])) {
                IntStream.rangeClosed(match.first(), match.last()).forEach(i -> held[i] = true);
                kept.add(match);
            }
        }
        List<Cover> covers = new ArrayList<>();
        for (Redactor.Match match : kept) {
            covers.add(new Cover(redactor.placeholder(match), boxes(reading.words(), match)));
        }
        if (!covers.isEmpty()) {
            coveredFields.put(attachment.path(), field);
            coverings.add(new ChatRequest.Covering(attachment, ImageCoverMargins.add(reading.words(), covers, kept)));
        }
    }

    private static boolean glued(Redactor.Match match, List<Candidate> all, List<AttachmentText.Word> words) {
        long lines = lines(match, words);
        if (Detector.SECRET.equals(match.detector()) || lines < 2) {
            return false;
        }
        return all.stream()
                .map(Candidate::match)
                .anyMatch(inner -> inner.detector().equals(match.detector())
                        && inner.first() >= match.first()
                        && inner.last() <= match.last()
                        && lines(inner, words) < lines);
    }

    private static long lines(Redactor.Match match, List<AttachmentText.Word> words) {
        return words.subList(match.first(), match.last() + 1).stream()
                .mapToInt(AttachmentText.Word::line)
                .distinct()
                .count();
    }

    private static List<AttachmentText.Box> boxes(List<AttachmentText.Word> words, Redactor.Match match) {
        List<AttachmentText.Box> boxes = new ArrayList<>();
        int start = match.first();
        while (start <= match.last()) {
            int end = start;
            while (end < match.last()
                    && words.get(end + 1).line() == words.get(start).line()) {
                end++;
            }
            boxes.add(merged(words, start, end));
            start = end + 1;
        }
        return boxes;
    }

    private static AttachmentText.Box merged(List<AttachmentText.Word> words, int first, int last) {
        List<AttachmentText.Box> boxes = words.subList(first, last + 1).stream()
                .map(AttachmentText.Word::box)
                .toList();
        double left = boxes.stream().mapToDouble(AttachmentText.Box::x).min().orElseThrow();
        double top = boxes.stream().mapToDouble(AttachmentText.Box::y).min().orElseThrow();
        double right =
                boxes.stream().mapToDouble(box -> box.x() + box.width()).max().orElseThrow();
        double bottom =
                boxes.stream().mapToDouble(box -> box.y() + box.height()).max().orElseThrow();
        double height = bottom - top;
        int line = words.get(first).line();
        if (first > 0 && words.get(first - 1).line() == line) {
            double before =
                    words.get(first - 1).box().x() + words.get(first - 1).box().width();
            left = Math.min(left, Math.max(left - height, before + 1));
        } else {
            left -= height / 2;
        }
        if (last + 1 < words.size() && words.get(last + 1).line() == line) {
            right = Math.max(
                    right, Math.min(right + height, words.get(last + 1).box().x() - 1));
        } else {
            right += height / 2;
        }
        return new AttachmentText.Box(boxes.getFirst().page(), left, top, right - left, height);
    }

    private void text(ObjectNode node, String key, Place place) {
        if (node.path(key).isString()) {
            node.put(key, redactor.redact(node.path(key).stringValue()));
        } else {
            fixed(node.path(key), place);
        }
    }

    private void json(ObjectNode node, String key, Place place) {
        if (!node.path(key).isString()) {
            fixed(node.path(key), place);
            return;
        }
        String text = node.path(key).stringValue();
        JsonNode parsed;
        try {
            parsed = ChatRequest.JSON.readTree(text);
        } catch (JacksonException e) {
            node.put(key, redactor.redact(text));
            return;
        }
        if (parsed.isContainer()) {
            keys(parsed, place);
            if (ChatRequest.mapStrings(parsed, redactor::redact)) {
                node.put(key, ChatRequest.JSON.writeValueAsString(parsed));
            }
        } else {
            node.put(key, redactor.redact(text));
        }
    }

    private void other(ObjectNode node, String key, Place place) {
        JsonNode value = node.path(key);
        if (MACHINE_KEYS.contains(key) && value.isString()) {
            return;
        }
        fixed(value, place);
    }

    private void fixed(JsonNode value, Place place) {
        if (found != null) {
            return;
        }
        if (value.isString()) {
            check(value.stringValue(), place, ChatRequest.FixedMatch.Kind.VALUE);
        } else if (value instanceof ObjectNode object) {
            for (String key : names(object)) {
                fixed(object.path(key), place.key(key));
            }
        } else if (value instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                fixed(array.get(i), place.index(i));
            }
        }
    }

    private void check(String text, Place place, ChatRequest.FixedMatch.Kind kind) {
        if (found != null) {
            return;
        }
        redactor.check(text)
                .ifPresent(detector -> found = new ChatRequest.FixedMatch(place.toString(), detector, kind));
    }

    private void keys(JsonNode node, Place place) {
        if (found != null) {
            return;
        }
        if (node instanceof ObjectNode object) {
            for (String key : names(object)) {
                check(key, place, ChatRequest.FixedMatch.Kind.KEY);
                keys(object.path(key), place.key(key));
            }
        } else if (node instanceof ArrayNode array) {
            for (int i = 0; i < array.size(); i++) {
                keys(array.get(i), place.index(i));
            }
        }
    }

    private void each(JsonNode value, Place place, BiConsumer<ObjectNode, Place> walk) {
        if (!(value instanceof ArrayNode array)) {
            fixed(value, place);
            return;
        }
        for (int i = 0; i < array.size(); i++) {
            if (array.get(i) instanceof ObjectNode object) {
                walk.accept(object, place.index(i));
            } else {
                fixed(array.get(i), place.index(i));
            }
        }
    }

    private static List<String> names(ObjectNode node) {
        return new ArrayList<>(node.propertyNames());
    }

    private static List<String> ordered(ObjectNode body, List<String> first) {
        List<String> keys = new ArrayList<>(first.stream().filter(body::has).toList());
        names(body).stream().filter(key -> !first.contains(key)).forEach(keys::add);
        return keys;
    }

    private record Candidate(int index, Redactor.Match match) {}

    private interface KeyWalk {

        void walk(ObjectNode node, String key, Place place);
    }

    private record Place(@Nullable Place parent, String name) {

        Place key(String key) {
            return new Place(this, key);
        }

        Place index(int index) {
            return new Place(this, "[" + index + "]");
        }

        @Override
        public String toString() {
            if (parent == null) {
                return name;
            }
            return parent + (name.startsWith("[") ? "" : ".") + name;
        }
    }
}
