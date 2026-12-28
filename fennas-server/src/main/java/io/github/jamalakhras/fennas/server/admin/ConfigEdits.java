package io.github.jamalakhras.fennas.server.admin;

import io.github.jamalakhras.fennas.core.budget.Period;
import io.github.jamalakhras.fennas.core.config.TenantKey;
import io.github.jamalakhras.fennas.gateway.ConfigOperation;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

final class ConfigEdits {

    private static final int MOST_CHARACTERS = 200;
    private static final int MOST_ITEMS = 200;
    private static final BigDecimal LARGEST_LIMIT = BigDecimal.valueOf(Long.MAX_VALUE, 9);

    private ConfigEdits() {}

    static ConfigOperation guardMode(String policy, int index, @Nullable String mode) {
        if (!"enforce".equals(mode) && !"monitor".equals(mode)) {
            throw new BadEdit("mode must be enforce or monitor, was " + mode);
        }
        return new ConfigOperation("guard-mode", "policies." + policy + ".guards[" + index + "]", document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            Map<String, Object> policies = mapOf(root.get("policies"));
            if (!policies.containsKey(policy)) {
                throw new NotFound("No policy named '" + policy + "'");
            }
            Map<String, Object> entry = mapOf(policies.get(policy));
            List<Object> guards = listOf(entry.get("guards"));
            if (index < 0 || index >= guards.size()) {
                throw new NotFound("Policy '" + policy + "' has no guard " + index);
            }
            Map<String, Object> guard = mapOf(guards.get(index));
            if ("monitor".equals(mode)) {
                guard.put("mode", "monitor");
            } else {
                guard.remove("mode");
            }
            guards.set(index, guard);
            entry.put("guards", guards);
            policies.put(policy, entry);
            root.put("policies", policies);
            return root;
        });
    }

    static ConfigOperation budget(String tenant, @Nullable String limit, @Nullable String period) {
        BigDecimal amount;
        try {
            amount = new BigDecimal(String.valueOf(limit));
        } catch (NumberFormatException e) {
            throw new BadEdit("limit must be a number that is not negative, was " + limit);
        }
        if (amount.signum() < 0) {
            throw new BadEdit("limit must be a number that is not negative, was " + limit);
        }
        BigDecimal trimmed = amount.stripTrailingZeros();
        if (trimmed.scale() > 9) {
            throw new BadEdit("limit has more than 9 decimal places, was " + limit);
        }
        if (trimmed.precision() - trimmed.scale() > 10 || trimmed.compareTo(LARGEST_LIMIT) > 0) {
            throw new BadEdit("limit is too large, was " + limit);
        }
        String name;
        try {
            name = Period.fromConfigName(String.valueOf(period)).configName();
        } catch (IllegalArgumentException e) {
            throw new BadEdit(String.valueOf(e.getMessage()));
        }
        return new ConfigOperation("tenant-budget", "tenants." + tenant + ".budget", document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            Map<String, Object> tenants = mapOf(root.get("tenants"));
            if (!tenants.containsKey(tenant)) {
                throw new NotFound("No tenant named '" + tenant + "'");
            }
            Map<String, Object> entry = mapOf(tenants.get(tenant));
            Map<String, Object> budget = new LinkedHashMap<>();
            budget.put("limit", amount);
            budget.put("period", name);
            entry.put("budget", budget);
            tenants.put(tenant, entry);
            root.put("tenants", tenants);
            return root;
        });
    }

    static ConfigOperation addKey(String tenant, String id, String sha256) {
        return addKey(tenant, id, sha256, TenantKey.Scope.INFERENCE);
    }

    static ConfigOperation addKey(String tenant, String id, String sha256, TenantKey.Scope scope) {
        return new ConfigOperation("key-create", "keys[" + id + "]", document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            if (!mapOf(root.get("tenants")).containsKey(tenant)) {
                throw new NotFound("No tenant named '" + tenant + "'");
            }
            Map<String, Object> key = new LinkedHashMap<>();
            key.put("id", id);
            key.put("tenant", tenant);
            key.put("sha256", sha256);
            if (scope != TenantKey.Scope.INFERENCE) {
                key.put("scope", scope.configName());
            }
            List<Object> keys = listOf(root.get("keys"));
            keys.add(key);
            root.put("keys", keys);
            return root;
        });
    }

    static ConfigOperation removeKey(String id) {
        return new ConfigOperation("key-revoke", "keys[" + id + "]", document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            List<Object> keys = listOf(root.get("keys"));
            if (!keys.removeIf(key -> id.equals(mapOf(key).get("id")))) {
                throw new NotFound("No key with the ID " + id);
            }
            root.put("keys", keys);
            return root;
        });
    }

    static String text(String field, @Nullable String value) {
        if (value == null || value.isBlank()) {
            throw new BadEdit(field + " is required");
        }
        if (value.length() > MOST_CHARACTERS) {
            throw new BadEdit(field + " must be at most " + MOST_CHARACTERS + " characters");
        }
        return value;
    }

    static List<String> textList(String field, @Nullable List<@Nullable String> values) {
        if (values == null || values.size() > MOST_ITEMS || values.stream().anyMatch(Objects::isNull)) {
            throw new BadEdit(field + " must be a list of at most " + MOST_ITEMS + " items");
        }
        return values.stream().map(Objects::requireNonNull).toList();
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> mapOf(@Nullable Object value) {
        return value instanceof Map<?, ?> map ? new LinkedHashMap<>((Map<String, Object>) map) : new LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    static List<Object> listOf(@Nullable Object value) {
        return value instanceof List<?> list ? new ArrayList<>((List<Object>) list) : new ArrayList<>();
    }

    static final class NotFound extends RuntimeException {

        private static final long serialVersionUID = 1L;

        NotFound(String message) {
            super(message);
        }
    }

    static final class Conflict extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String code;

        Conflict(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    static final class BadEdit extends RuntimeException {

        private static final long serialVersionUID = 1L;

        BadEdit(String message) {
            super(message);
        }
    }
}
