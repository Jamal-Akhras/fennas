package io.github.jamalakhras.fennas.server.admin;

import io.github.jamalakhras.fennas.core.config.AuditSettings;
import io.github.jamalakhras.fennas.core.config.GatewayConfig;
import io.github.jamalakhras.fennas.core.config.Model;
import io.github.jamalakhras.fennas.core.config.Provider;
import io.github.jamalakhras.fennas.core.config.Tenant;
import io.github.jamalakhras.fennas.core.limit.Limits;
import io.github.jamalakhras.fennas.core.money.ModelPrice;
import io.github.jamalakhras.fennas.core.policy.DataClassGuard;
import io.github.jamalakhras.fennas.core.policy.Guard;
import io.github.jamalakhras.fennas.core.policy.MonitoredGuard;
import io.github.jamalakhras.fennas.core.policy.Policy;
import io.github.jamalakhras.fennas.core.policy.RequestSizeGuard;
import io.github.jamalakhras.fennas.core.policy.ToolNamesGuard;
import io.github.jamalakhras.fennas.core.redact.Detector;
import io.github.jamalakhras.fennas.gateway.Gateway;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Configuration", description = "The configuration this instance runs")
@RequestMapping(path = "/admin/v1", produces = MediaType.APPLICATION_JSON_VALUE)
class ConfigViewController {

    private final Gateway gateway;
    private final ConfigEditor editor;

    ConfigViewController(Gateway gateway, ConfigEditor editor) {
        this.gateway = gateway;
        this.editor = editor;
    }

    @GetMapping("/config")
    @Operation(
            summary = "Show the running config",
            description = "The config this instance is running, as a view and not the file: secrets are shown as the"
                    + " variable that holds them, and key hashes, detector patterns and detector terms are left out.")
    @ApiResponse(responseCode = "200", description = "The running config")
    ConfigView config() {
        return view(gateway.configVersion(), editor.on(), editor.rewritten(), gateway.config());
    }

    static ConfigView view(String version, boolean managed, boolean rewritten, GatewayConfig config) {
        return new ConfigView(
                version,
                managed ? "managed" : "read-only",
                rewritten,
                config.dataClasses(),
                detectors(config.policies()),
                sorted(config.providers(), ConfigViewController::provider),
                sorted(config.models(), ConfigViewController::model),
                sorted(config.tenants(), ConfigViewController::tenant),
                config.keys().stream()
                        .map(key ->
                                new KeyView(key.id(), key.tenant(), key.scope().configName()))
                        .toList(),
                sorted(config.policies(), ConfigViewController::policy),
                audit(config.audit()));
    }

    private static <T, V> List<V> sorted(Map<String, T> byName, BiFunction<String, T, V> view) {
        return new TreeMap<>(byName)
                .entrySet().stream()
                        .map(entry -> view.apply(entry.getKey(), entry.getValue()))
                        .toList();
    }

    private static ProviderView provider(String name, Provider provider) {
        return new ProviderView(
                name,
                provider.format().configName(),
                provider.baseUrl().getAuthority(),
                provider.region(),
                provider.concurrent(),
                Objects.toString(provider.apiKey(), null));
    }

    private static ModelView model(String name, Model model) {
        ModelPrice price = model.price();
        return new ModelView(
                name,
                model.provider(),
                model.upstream(),
                price.equals(ModelPrice.free(price.currency())),
                model.maxOutputTokens() == null ? null : model.maxOutputTokens().cap(),
                model.fallback());
    }

    private static TenantView tenant(String name, Tenant tenant) {
        var budget = tenant.budget();
        String policy = tenant.policy();
        Limits limits = tenant.limits();
        return new TenantView(
                name,
                tenant.dataClass(),
                policy == null ? GatewayConfig.DEFAULT_POLICY : policy,
                tenant.models(),
                budget == null
                        ? null
                        : new BudgetView(
                                LiveViews.plain(budget.limit()),
                                budget.limit().currency().getCurrencyCode(),
                                budget.period().configName()),
                new LimitsView(limits.requestsPerMinute(), limits.tokensPerMinute(), limits.concurrent()),
                tenant.userHeader() != null,
                tenant.showCosts(),
                tenant.userHeader());
    }

    private static List<String> detectors(Map<String, Policy> policies) {
        Set<Detector> detectors = new TreeSet<>(Detector.BUILT_IN);
        policies.values().forEach(policy -> {
            detectors.addAll(policy.redact().keySet());
            detectors.addAll(policy.refuse().keySet());
        });
        return detectors.stream().map(Detector::configName).toList();
    }

    private static PolicyView policy(String name, Policy policy) {
        return new PolicyView(
                name,
                policy.guards().stream().map(ConfigViewController::guard).toList(),
                named(policy.features(), feature -> feature.configName()),
                named(policy.redact(), detector -> detector.configName()),
                named(policy.refuse(), detector -> detector.configName()));
    }

    private static <K> Map<String, List<String>> named(Map<K, List<String>> byKey, Function<K, String> name) {
        Map<String, List<String>> named = new TreeMap<>();
        byKey.forEach((key, dataClasses) -> named.put(name.apply(key), dataClasses));
        return named;
    }

    private static GuardView guard(Guard guard) {
        String mode = guard instanceof MonitoredGuard ? "monitor" : "enforce";
        Guard underlying = MonitoredGuard.underlying(guard);
        Long maxBytes = null;
        Map<String, List<String>> regions = null;
        List<String> allow = null;
        List<String> refuse = null;
        if (underlying instanceof RequestSizeGuard size) {
            maxBytes = size.maxBytes();
        } else if (underlying instanceof DataClassGuard dataClass) {
            regions = new TreeMap<>(dataClass.regions());
        } else if (underlying instanceof ToolNamesGuard toolNames) {
            allow = toolNames.allow();
            refuse = toolNames.refuse();
        }
        return new GuardView(guard.type(), mode, maxBytes, regions, allow, refuse);
    }

    private static AuditView audit(AuditSettings audit) {
        if (audit instanceof AuditSettings.Enabled enabled) {
            return new AuditView(enabled.synchronous() ? "sync" : "async", enabled.publicKey());
        }
        return new AuditView("off", null);
    }

    record ConfigView(
            String version,
            String edits,
            boolean rewritten,
            List<String> dataClasses,
            List<String> detectors,
            List<ProviderView> providers,
            List<ModelView> models,
            List<TenantView> tenants,
            List<KeyView> keys,
            List<PolicyView> policies,
            AuditView audit) {}

    record ProviderView(
            String name,
            String format,
            String host,
            @Nullable String region,
            @Nullable Long concurrent,
            @Nullable String apiKey) {}

    record ModelView(
            String name,
            String provider,
            String upstream,
            boolean free,
            @Nullable Long outputCap,
            List<String> fallback) {}

    record TenantView(
            String name,
            @Nullable String dataClass,
            String policy,
            List<String> models,
            @Nullable BudgetView budget,
            LimitsView limits,
            boolean attributesUsers,
            boolean showsCosts,
            @Nullable String userHeader) {}

    record BudgetView(String limit, String currency, String period) {}

    record LimitsView(
            @Nullable Long requestsPerMinute,
            @Nullable Long tokensPerMinute,
            @Nullable Long concurrent) {}

    record KeyView(
            String id,
            String tenant,

            @Schema(allowableValues = {"inference", "receipts"})
            String scope) {}

    record PolicyView(
            String name,
            List<GuardView> guards,
            Map<String, List<String>> features,
            Map<String, List<String>> redact,
            Map<String, List<String>> refuse) {}

    record GuardView(
            String type,
            String mode,
            @Nullable Long maxBytes,
            @Nullable Map<String, List<String>> regions,
            @Nullable List<String> allow,
            @Nullable List<String> refuse) {}

    record AuditView(String mode, @Nullable String publicKey) {}
}
