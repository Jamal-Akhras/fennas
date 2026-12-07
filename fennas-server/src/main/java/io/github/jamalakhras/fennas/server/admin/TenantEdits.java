package io.github.jamalakhras.fennas.server.admin;

import static io.github.jamalakhras.fennas.server.admin.ConfigEdits.listOf;
import static io.github.jamalakhras.fennas.server.admin.ConfigEdits.mapOf;

import io.github.jamalakhras.fennas.gateway.ConfigOperation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

final class TenantEdits {

    private TenantEdits() {}

    static ConfigOperation models(String tenant, @Nullable List<@Nullable String> models) {
        List<String> chosen = ConfigEdits.textList("models", models);
        return change("tenant-models", tenant, "models", entry -> entry.put("models", new ArrayList<>(chosen)));
    }

    static ConfigOperation policy(String tenant, @Nullable String policy) {
        String chosen = ConfigEdits.text("policy", policy);
        return change("tenant-policy", tenant, "policy", entry -> entry.put("policy", chosen));
    }

    static ConfigOperation dataClass(String tenant, @Nullable String dataClass) {
        String chosen = dataClass == null ? null : ConfigEdits.text("dataClass", dataClass);
        return change("tenant-data-class", tenant, "dataClass", entry -> setOrRemove(entry, "dataClass", chosen));
    }

    static ConfigOperation limits(
            String tenant,
            @Nullable Long requestsPerMinute,
            @Nullable Long tokensPerMinute,
            @Nullable Long concurrent) {
        return change("tenant-limits", tenant, "limits", entry -> {
            Map<String, Object> limits = new LinkedHashMap<>();
            if (requestsPerMinute != null) {
                limits.put("requestsPerMinute", requestsPerMinute);
            }
            if (tokensPerMinute != null) {
                limits.put("tokensPerMinute", tokensPerMinute);
            }
            if (concurrent != null) {
                limits.put("concurrent", concurrent);
            }
            setOrRemove(entry, "limits", limits.isEmpty() ? null : limits);
        });
    }

    static ConfigOperation removeBudget(String tenant) {
        return change("tenant-budget-remove", tenant, "budget", entry -> entry.remove("budget"));
    }

    static ConfigOperation showCosts(String tenant, @Nullable Boolean showCosts) {
        if (showCosts == null) {
            throw new ConfigEdits.BadEdit("showCosts is required");
        }
        return change(
                "tenant-show-costs",
                tenant,
                "showCosts",
                entry -> setOrRemove(entry, "showCosts", showCosts ? true : null));
    }

    static ConfigOperation userHeader(String tenant, @Nullable String userHeader) {
        String chosen = userHeader == null ? null : ConfigEdits.text("userHeader", userHeader);
        return change("tenant-user-header", tenant, "userHeader", entry -> setOrRemove(entry, "userHeader", chosen));
    }

    static ConfigOperation add(
            @Nullable String name,
            @Nullable List<@Nullable String> models,
            @Nullable String dataClass,
            @Nullable String policy) {
        String added = ConfigEdits.text("name", name);
        List<String> chosen = ConfigEdits.textList("models", models);
        String chosenDataClass = dataClass == null ? null : ConfigEdits.text("dataClass", dataClass);
        String chosenPolicy = policy == null ? null : ConfigEdits.text("policy", policy);
        return new ConfigOperation("tenant-add", "tenants." + added, document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            Map<String, Object> tenants = mapOf(root.get("tenants"));
            if (tenants.containsKey(added)) {
                throw new ConfigEdits.Conflict("already_exists", "A tenant named '" + added + "' already exists");
            }
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("models", new ArrayList<>(chosen));
            setOrRemove(entry, "dataClass", chosenDataClass);
            setOrRemove(entry, "policy", chosenPolicy);
            tenants.put(added, entry);
            root.put("tenants", tenants);
            return root;
        });
    }

    static ConfigOperation remove(String tenant) {
        return new ConfigOperation("tenant-remove", "tenants." + tenant, document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            Map<String, Object> tenants = mapOf(root.get("tenants"));
            if (!tenants.containsKey(tenant)) {
                throw new ConfigEdits.NotFound("No tenant named '" + tenant + "'");
            }
            long keys = listOf(root.get("keys")).stream()
                    .filter(key -> tenant.equals(mapOf(key).get("tenant")))
                    .count();
            if (keys > 0) {
                throw new ConfigEdits.Conflict(
                        "in_use",
                        "Tenant '" + tenant + "' still has " + keys + (keys == 1 ? " key" : " keys")
                                + ". Revoke them first");
            }
            tenants.remove(tenant);
            root.put("tenants", tenants);
            return root;
        });
    }

    private static void setOrRemove(Map<String, Object> entry, String key, @Nullable Object value) {
        if (value == null) {
            entry.remove(key);
        } else {
            entry.put(key, value);
        }
    }

    private static ConfigOperation change(
            String name, String tenant, String setting, Consumer<Map<String, Object>> change) {
        return new ConfigOperation(name, "tenants." + tenant + "." + setting, document -> {
            Map<String, Object> root = new LinkedHashMap<>(document);
            Map<String, Object> tenants = mapOf(root.get("tenants"));
            if (!tenants.containsKey(tenant)) {
                throw new ConfigEdits.NotFound("No tenant named '" + tenant + "'");
            }
            Map<String, Object> entry = mapOf(tenants.get(tenant));
            change.accept(entry);
            tenants.put(tenant, entry);
            root.put("tenants", tenants);
            return root;
        });
    }
}
