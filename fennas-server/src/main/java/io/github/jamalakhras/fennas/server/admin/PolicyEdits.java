package io.github.jamalakhras.fennas.server.admin;

import static io.github.jamalakhras.fennas.server.admin.ConfigEdits.listOf;
import static io.github.jamalakhras.fennas.server.admin.ConfigEdits.mapOf;

import io.github.jamalakhras.fennas.core.config.GatewayConfig;
import io.github.jamalakhras.fennas.core.policy.DataClassGuard;
import io.github.jamalakhras.fennas.core.policy.Feature;
import io.github.jamalakhras.fennas.core.policy.RequestSizeGuard;
import io.github.jamalakhras.fennas.core.policy.ToolNamesGuard;
import io.github.jamalakhras.fennas.gateway.ConfigOperation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

final class PolicyEdits {

    private PolicyEdits() {}

    static ConfigOperation addGuard(
            String policy,
            @Nullable String type,
            @Nullable String mode,
            @Nullable Long maxBytes,
            @Nullable Map<String, @Nullable List<@Nullable String>> regions,
            @Nullable List<@Nullable String> allow,
            @Nullable List<@Nullable String> refuse) {
        if (mode != null && !"enforce".equals(mode) && !"monitor".equals(mode)) {
            throw new ConfigEdits.BadEdit("mode must be enforce or monitor, was " + mode);
        }
        String kind = String.valueOf(type);
        Map<String, Object> settings = settings(kind, maxBytes, regions, allow, refuse);
        return change("guard-add", policy, "guards", entry -> {
            Map<String, Object> guard = new LinkedHashMap<>();
            guard.put("type", kind);
            guard.putAll(settings);
            if ("monitor".equals(mode)) {
                guard.put("mode", "monitor");
            }
            List<Object> guards = listOf(entry.get("guards"));
            guards.add(guard);
            entry.put("guards", guards);
        });
    }

    static ConfigOperation guardSettings(
            String policy,
            int index,
            @Nullable String type,
            @Nullable String mode,
            @Nullable Long maxBytes,
            @Nullable Map<String, @Nullable List<@Nullable String>> regions,
            @Nullable List<@Nullable String> allow,
            @Nullable List<@Nullable String> refuse) {
        if (mode != null) {
            throw new ConfigEdits.BadEdit("mode is changed with PUT /policies/{policy}/guards/{index}/mode");
        }
        String kind = String.valueOf(type);
        Map<String, Object> settings = settings(kind, maxBytes, regions, allow, refuse);
        return change("guard-settings", policy, "guards[" + index + "]", entry -> {
            List<Object> guards = listOf(entry.get("guards"));
            Map<String, Object> existing = guardAt(guards, policy, index);
            if (!kind.equals(existing.get("type"))) {
                throw new ConfigEdits.BadEdit("Guard " + index + " of policy '" + policy + "' is a "
                        + existing.get("type") + " guard, not a " + kind + " guard");
            }
            Map<String, Object> guard = new LinkedHashMap<>();
            guard.put("type", kind);
            guard.putAll(settings);
            if (existing.containsKey("mode")) {
                guard.put("mode", existing.get("mode"));
            }
            guards.set(index, guard);
            entry.put("guards", guards);
        });
    }

    static ConfigOperation removeGuard(String policy, int index) {
        return change("guard-remove", policy, "guards[" + index + "]", entry -> {
            List<Object> guards = listOf(entry.get("guards"));
            guardAt(guards, policy, index);
            guards.remove(index);
            if (guards.isEmpty()) {
                entry.remove("guards");
            } else {
                entry.put("guards", guards);
            }
        });
    }

    static ConfigOperation feature(String policy, String feature, @Nullable List<@Nullable String> dataClasses) {
        String name;
        try {
            name = Feature.fromConfigName(feature).configName();
        } catch (IllegalArgumentException e) {
            throw new ConfigEdits.BadEdit(String.valueOf(e.getMessage()));
        }
        return setList("policy-feature", policy, "features", name, dataClasses);
    }

    static ConfigOperation redact(String policy, String detector, @Nullable List<@Nullable String> dataClasses) {
        return setList("policy-redact", policy, "redact", detector, dataClasses);
    }

    static ConfigOperation refuse(String policy, String detector, @Nullable List<@Nullable String> dataClasses) {
        return setList("policy-refuse", policy, "refuse", detector, dataClasses);
    }

    private static ConfigOperation setList(
            String operation, String policy, String section, String key, @Nullable List<@Nullable String> dataClasses) {
        List<String> chosen = ConfigEdits.textList("dataClasses", dataClasses);
        return change(operation, policy, section + "." + key, entry -> {
            Map<String, Object> lists = mapOf(entry.get(section));
            if (chosen.isEmpty()) {
                lists.remove(key);
            } else {
                lists.put(key, new ArrayList<>(chosen));
            }
            if (lists.isEmpty()) {
                entry.remove(section);
            } else {
                entry.put(section, lists);
            }
        });
    }

    static ConfigOperation add(@Nullable String name, @Nullable String from) {
        String added = ConfigEdits.text("name", name);
        String source = from == null ? null : ConfigEdits.text("from", from);
        return new ConfigOperation("policy-add", "policies." + added, document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            Map<String, Object> policies = mapOf(root.get("policies"));
            if (policies.containsKey(added)) {
                throw new ConfigEdits.Conflict("already_exists", "A policy named '" + added + "' already exists");
            }
            if (source == null) {
                policies.put(added, new LinkedHashMap<>());
            } else if (policies.containsKey(source)) {
                policies.put(added, copy(policies.get(source)));
            } else {
                throw new ConfigEdits.NotFound("No policy named '" + source + "'");
            }
            root.put("policies", policies);
            return root;
        });
    }

    static ConfigOperation remove(String policy) {
        return new ConfigOperation("policy-remove", "policies." + policy, document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            Map<String, Object> policies = mapOf(root.get("policies"));
            if (!policies.containsKey(policy)) {
                throw new ConfigEdits.NotFound("No policy named '" + policy + "'");
            }
            List<String> users = new ArrayList<>();
            mapOf(root.get("tenants")).forEach((tenant, entry) -> {
                Object chosen = mapOf(entry).get("policy");
                if (policy.equals(chosen) || (chosen == null && GatewayConfig.DEFAULT_POLICY.equals(policy))) {
                    users.add(tenant);
                }
            });
            if (!users.isEmpty()) {
                throw new ConfigEdits.Conflict(
                        "in_use",
                        "Policy '" + policy + "' is used by tenants " + String.join(", ", users)
                                + ". Give them another policy first");
            }
            policies.remove(policy);
            root.put("policies", policies);
            return root;
        });
    }

    private static Object copy(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copied = new LinkedHashMap<>();
            map.forEach((key, item) -> copied.put(String.valueOf(key), copy(item)));
            return copied;
        }
        if (value instanceof List<?> list) {
            List<Object> copied = new ArrayList<>();
            list.forEach(item -> copied.add(copy(item)));
            return copied;
        }
        return value;
    }

    private static Map<String, Object> guardAt(List<Object> guards, String policy, int index) {
        if (index < 0 || index >= guards.size()) {
            throw new ConfigEdits.NotFound("Policy '" + policy + "' has no guard " + index);
        }
        return mapOf(guards.get(index));
    }

    private static Map<String, Object> settings(
            String type,
            @Nullable Long maxBytes,
            @Nullable Map<String, @Nullable List<@Nullable String>> regions,
            @Nullable List<@Nullable String> allow,
            @Nullable List<@Nullable String> refuse) {
        Map<String, Object> settings = new LinkedHashMap<>();
        switch (type) {
            case RequestSizeGuard.TYPE -> {
                rejectIfGiven(type, "regions", regions);
                rejectIfGiven(type, "allow", allow);
                rejectIfGiven(type, "refuse", refuse);
                if (maxBytes == null) {
                    throw new ConfigEdits.BadEdit("maxBytes is required for a " + type + " guard");
                }
                settings.put("maxBytes", maxBytes);
            }
            case DataClassGuard.TYPE -> {
                rejectIfGiven(type, "maxBytes", maxBytes);
                rejectIfGiven(type, "allow", allow);
                rejectIfGiven(type, "refuse", refuse);
                if (regions == null) {
                    throw new ConfigEdits.BadEdit("regions is required for a " + type + " guard");
                }
                Map<String, Object> chosen = new LinkedHashMap<>();
                for (Map.Entry<String, @Nullable List<@Nullable String>> region : regions.entrySet()) {
                    chosen.put(
                            region.getKey(),
                            new ArrayList<>(ConfigEdits.textList("regions." + region.getKey(), region.getValue())));
                }
                settings.put("regions", chosen);
            }
            case ToolNamesGuard.TYPE -> {
                rejectIfGiven(type, "maxBytes", maxBytes);
                rejectIfGiven(type, "regions", regions);
                putIfNotEmpty(settings, "allow", allow);
                putIfNotEmpty(settings, "refuse", refuse);
            }
            default ->
                throw new ConfigEdits.BadEdit("type must be one of " + RequestSizeGuard.TYPE + ", "
                        + DataClassGuard.TYPE + ", " + ToolNamesGuard.TYPE + ", was " + type);
        }
        return settings;
    }

    private static void rejectIfGiven(String type, String field, @Nullable Object value) {
        if (value != null) {
            throw new ConfigEdits.BadEdit(field + " does not belong to a " + type + " guard");
        }
    }

    private static void putIfNotEmpty(
            Map<String, Object> settings, String field, @Nullable List<@Nullable String> values) {
        if (values == null) {
            return;
        }
        List<String> chosen = ConfigEdits.textList(field, values);
        if (!chosen.isEmpty()) {
            settings.put(field, new ArrayList<>(chosen));
        }
    }

    private static ConfigOperation change(
            String name, String policy, String setting, Consumer<Map<String, Object>> change) {
        return new ConfigOperation(name, "policies." + policy + "." + setting, document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            Map<String, Object> policies = mapOf(root.get("policies"));
            if (!policies.containsKey(policy)) {
                throw new ConfigEdits.NotFound("No policy named '" + policy + "'");
            }
            Map<String, Object> entry = mapOf(policies.get(policy));
            change.accept(entry);
            policies.put(policy, entry);
            root.put("policies", policies);
            return root;
        });
    }
}
