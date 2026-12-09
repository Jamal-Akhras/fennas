package io.github.jamalakhras.fennas.core.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.budget.Budget;
import io.github.jamalakhras.fennas.core.budget.Period;
import io.github.jamalakhras.fennas.core.limit.Limits;
import io.github.jamalakhras.fennas.core.money.ModelPrice;
import io.github.jamalakhras.fennas.core.money.Prices;
import io.github.jamalakhras.fennas.core.money.SearchPrice;
import io.github.jamalakhras.fennas.core.policy.Admission;
import io.github.jamalakhras.fennas.core.policy.DataClassGuard;
import io.github.jamalakhras.fennas.core.policy.Decision;
import io.github.jamalakhras.fennas.core.policy.Feature;
import io.github.jamalakhras.fennas.core.policy.GuardStep;
import io.github.jamalakhras.fennas.core.policy.Policy;
import io.github.jamalakhras.fennas.core.policy.Refusal;
import io.github.jamalakhras.fennas.core.policy.RequestFeatures;
import io.github.jamalakhras.fennas.core.policy.RequestSizeGuard;
import io.github.jamalakhras.fennas.core.redact.Detector;
import java.net.URI;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class GatewayConfigTest {

    private static final List<String> DATA_CLASSES = List.of("public", "internal", "confidential");
    private static final Provider OLLAMA = provider("local");
    private static final Provider ANTHROPIC = provider("us");
    private static final Provider MESSAGES = new Provider(
            WireFormat.ANTHROPIC, URI.create("https://api.example.com"), null, "us", Duration.ofSeconds(30));
    private static final ModelPrice FREE = Prices.perMillion("0", "0", "0", "0");
    private static final OutputTokens OUTPUT = new OutputTokens(1_024, 4_096);
    private static final Model QWEN = new Model("ollama", "qwen3:32b", FREE, OUTPUT);
    private static final Map<String, Model> MODELS = Map.of(
            "qwen3", QWEN,
            "llama", new Model("ollama", "llama3.3:70b", FREE, null),
            "claude-sonnet", new Model("anthropic", "claude-sonnet-4-5", FREE, OUTPUT));
    private static final Policy STRICT = new Policy(List.of(
            new RequestSizeGuard(1_000),
            new DataClassGuard(Map.of(
                    "public", List.of("us", "local"),
                    "internal", List.of("us", "local"),
                    "confidential", List.of("local")))));
    private static final Policy ANY_SIZE =
            new Policy(List.of(new DataClassGuard(Map.of("public", List.of("us", "local")))));

    private final GatewayConfig config = config(Map.of(
            "support-bot", new Tenant(List.of("qwen3", "claude-sonnet"), "internal", null, null),
            "analytics", new Tenant(List.of("claude-sonnet"), "public", "any-size", null)));

    private static Provider provider(String region) {
        return new Provider(
                WireFormat.OPENAI, URI.create("https://api.example.com"), null, region, Duration.ofSeconds(30));
    }

    private static GatewayConfig config(Map<String, Tenant> tenants) {
        return config(
                Map.of("ollama", OLLAMA, "anthropic", ANTHROPIC),
                tenants,
                Map.of(GatewayConfig.DEFAULT_POLICY, STRICT, "any-size", ANY_SIZE, "open", Policy.NONE));
    }

    private static GatewayConfig config(
            Map<String, Provider> providers, Map<String, Tenant> tenants, Map<String, Policy> policies) {
        return config(DATA_CLASSES, providers, MODELS, tenants, policies);
    }

    private static GatewayConfig config(
            List<String> dataClasses,
            Map<String, Provider> providers,
            Map<String, Model> models,
            Map<String, Tenant> tenants,
            Map<String, Policy> policies) {
        return new GatewayConfig(dataClasses, providers, models, tenants, List.of(), policies, AuditSettings.DISABLED);
    }

    @Test
    void refusesAUserHeaderWhenTheAuditTrailIsOff() {
        var budget = new Budget(Prices.usd("10"), Period.MONTHLY);
        var tenant = new Tenant(List.of("qwen3"), "internal", "any-size", budget, false, Limits.NONE, "X-User");

        assertThatThrownBy(() -> config(Map.of("support-bot", tenant)))
                .hasMessage("tenants.support-bot.userHeader needs the audit trail, where the user is recorded,"
                        + " and audit.mode is off");
    }

    private Admission admit(String tenant, String model, @Nullable String requestedDataClass, long size) {
        return config.admit(
                tenant, config.route(tenant, model).orElseThrow(), requestedDataClass, size, RequestFeatures.NONE);
    }

    @Test
    void routesATenantToItsModels() {
        assertThat(config.route("support-bot", "qwen3"))
                .contains(new GatewayConfig.Route("qwen3", QWEN, "ollama", OLLAMA));
        assertThat(config.route("support-bot", "qwen3").orElseThrow().upstream())
                .isEqualTo("qwen3:32b");
        assertThat(config.routes("support-bot"))
                .extracting(GatewayConfig.Route::model)
                .containsExactly("qwen3", "claude-sonnet");
    }

    @Test
    void hidesModelsTheTenantMayNotUse() {
        assertThat(config.route("support-bot", "llama")).isEmpty();
        assertThat(config.route("support-bot", "gpt-5")).isEmpty();
        assertThat(config.route("billing", "qwen3")).isEmpty();
        assertThat(config.routes("billing")).isEmpty();
    }

    @Test
    void admitsARequestThatPassesEveryGuard() {
        Admission admission = admit("support-bot", "claude-sonnet", null, 500);

        assertThat(admission.admitted()).isTrue();
        assertThat(admission.dataClass()).isEqualTo("internal");
        assertThat(admission.steps())
                .extracting(GuardStep::guard)
                .containsExactly("request-features", "request-size", "data-class");
    }

    @Test
    void appliesAStricterDataClassFromTheRequest() {
        Admission admission = admit("support-bot", "claude-sonnet", "confidential", 500);

        assertThat(admission.admitted()).isFalse();
        assertThat(admission.dataClass()).isEqualTo("confidential");
        assertThat(admission.decision())
                .isEqualTo(Decision.deny(
                        Refusal.POLICY_DENIED,
                        "Data class 'confidential' may go only to regions [local]; the model 'claude-sonnet' is in"
                                + " region 'us'"));
        assertThat(admit("support-bot", "qwen3", "confidential", 500).admitted())
                .isTrue();
    }

    @Test
    void acceptsTheTenantsOwnDataClassFromTheRequest() {
        assertThat(admit("support-bot", "claude-sonnet", "internal", 500).admitted())
                .isTrue();
    }

    @Test
    void neverLetsARequestLoosenItsDataClass() {
        Admission admission = admit("support-bot", "qwen3", "public", 500);

        assertThat(admission.decision())
                .isEqualTo(Decision.deny(
                        Refusal.POLICY_DENIED, "Data class 'public' is less strict than this tenant's 'internal'"));
        assertThat(admission.steps()).isEmpty();
    }

    @Test
    void cutsAnOverLongDataClassInTheRefusal() {
        String asked = "s".repeat(5000);

        assertThat(admit("support-bot", "qwen3", asked, 500).decision())
                .isEqualTo(Decision.deny(
                        Refusal.INVALID_DATA_CLASS,
                        "Unknown data class '" + "s".repeat(99)
                                + "…'; this gateway defines [public, internal, confidential]"));
    }

    @Test
    void rejectsUnknownDataClasses() {
        Admission admission = admit("support-bot", "qwen3", "secret", 500);

        assertThat(admission.decision())
                .isEqualTo(Decision.deny(
                        Refusal.INVALID_DATA_CLASS,
                        "Unknown data class 'secret'; this gateway defines [public, internal, confidential]"));
    }

    @Test
    void stopsAtTheFirstGuardThatDenies() {
        Admission admission = admit("support-bot", "qwen3", null, 1_001);

        assertThat(admission.decision())
                .isEqualTo(Decision.deny(Refusal.TOO_LARGE, "The request is 1001 bytes; this policy allows 1000"));
        assertThat(admission.steps()).hasSize(2);
    }

    @Test
    void checksRequestFeaturesBeforeThePolicysGuards() {
        var features =
                new RequestFeatures(List.of("The field 'mcp_servers' is not allowed"), List.of(), Set.of(), List.of());

        Admission admission =
                config.admit("support-bot", config.route("support-bot", "qwen3").orElseThrow(), null, 1_001, features);

        assertThat(admission.decision())
                .isEqualTo(Decision.deny(Refusal.POLICY_DENIED, "The field 'mcp_servers' is not allowed"));
        assertThat(admission.steps()).extracting(GuardStep::guard).containsExactly("request-features");
    }

    @Test
    void usesTheTenantsOwnPolicyWhenItNamesOne() {
        assertThat(admit("analytics", "claude-sonnet", null, 1_000_000).admitted())
                .isTrue();
    }

    @Test
    void checksOnlyRequestFeaturesWhenThereIsNoDefaultPolicy() {
        var open = config(
                List.of(),
                Map.of("ollama", OLLAMA),
                Map.of("qwen3", QWEN),
                Map.of("support-bot", new Tenant(List.of("qwen3"), null, null, null)),
                Map.of());
        var route = open.route("support-bot", "qwen3").orElseThrow();

        Admission admission = open.admit("support-bot", route, null, Long.MAX_VALUE, RequestFeatures.NONE);

        assertThat(admission.admitted()).isTrue();
        assertThat(admission.dataClass()).isNull();
        assertThat(admission.steps()).extracting(GuardStep::guard).containsExactly("request-features");
    }

    @Test
    void requiresEveryTenantToHaveAKnownDataClassOnceClassesExist() {
        assertThatThrownBy(() -> config(Map.of("support-bot", new Tenant(List.of(), null, null, null))))
                .hasMessage("tenants.support-bot.dataClass is required because dataClasses are defined");
        assertThatThrownBy(() -> config(Map.of("support-bot", new Tenant(List.of(), "secret", null, null))))
                .hasMessage("tenants.support-bot.dataClass: no data class named 'secret'");
    }

    @Test
    void refusesATenantWhosePolicyCannotEnforceItsDataClass() {
        assertThatThrownBy(() -> config(Map.of("support-bot", new Tenant(List.of(), "internal", "open", null))))
                .hasMessage("tenants.support-bot: policy 'open' has no data-class guard, so data class 'internal'"
                        + " would not be enforced");
        assertThatThrownBy(() -> config(
                        DATA_CLASSES,
                        Map.of(),
                        Map.of(),
                        Map.of("support-bot", new Tenant(List.of(), "internal", null, null)),
                        Map.of()))
                .hasMessage("tenants.support-bot has no policy to enforce its data class; set"
                        + " tenants.support-bot.policy or define a 'default' policy");
    }

    @Test
    void checksTheDataClassesAFeatureNames() {
        var policies = Map.of(
                "p", new Policy(List.of(), Map.of(Feature.REMOTE_IMAGES, List.of("secret")), Map.of(), Map.of()));

        assertThatThrownBy(() -> config(DATA_CLASSES, Map.of(), Map.of(), Map.of(), policies))
                .hasMessage("policies.p.features.remote-images: no data class named 'secret'");
    }

    @Test
    void checksTheDataClassesADetectorNames() {
        var redacting =
                Map.of("p", new Policy(List.of(), Map.of(), Map.of(Detector.EMAIL, List.of("secret")), Map.of()));
        var refusing = Map.of("p", new Policy(List.of(), Map.of(), Map.of(), Map.of(Detector.CARD, List.of("top"))));

        assertThatThrownBy(() -> config(DATA_CLASSES, Map.of(), Map.of(), Map.of(), redacting))
                .hasMessage("policies.p.redact.email: no data class named 'secret'");
        assertThatThrownBy(() -> config(DATA_CLASSES, Map.of(), Map.of(), Map.of(), refusing))
                .hasMessage("policies.p.refuse.card: no data class named 'top'");
    }

    @Test
    void reportsTheFirstWrongDetectorInAFixedOrder() {
        var wrong = Map.of(
                "p",
                new Policy(
                        List.of(),
                        Map.of(),
                        Map.of(Detector.CARD, List.of("top"), Detector.EMAIL, List.of("secret")),
                        Map.of(Detector.SECRET, List.of("top"))));

        assertThatThrownBy(() -> config(DATA_CLASSES, Map.of(), Map.of(), Map.of(), wrong))
                .hasMessage("policies.p.redact.email: no data class named 'secret'");
    }

    @Test
    void refusesToBothRedactAndRefuseADetectorForOneDataClass() {
        var both = Map.of(
                "p",
                new Policy(
                        List.of(),
                        Map.of(),
                        Map.of(Detector.SECRET, List.of("public")),
                        Map.of(Detector.SECRET, List.of("internal", "public"))));

        assertThatThrownBy(() -> config(DATA_CLASSES, Map.of(), Map.of(), Map.of(), both))
                .hasMessage("policies.p: secret is both redacted and refused for data class 'public'; choose one");
    }

    private static final List<String> FOUR_CLASSES = List.of("public", "internal", "confidential", "restricted");

    private static GatewayConfig tenantsOn(Policy policy, Map<String, Tenant> tenants) {
        return config(
                FOUR_CLASSES,
                Map.of("ollama", OLLAMA, "anthropic", ANTHROPIC),
                MODELS,
                tenants,
                Map.of(GatewayConfig.DEFAULT_POLICY, policy));
    }

    private static Tenant tenantOf(String dataClass) {
        return new Tenant(List.of("qwen3"), dataClass, null, null);
    }

    private static Policy guarded(
            Map<Feature, List<String>> features,
            Map<Detector, List<String>> redact,
            Map<Detector, List<String>> refuse) {
        var regions = Map.of(
                "public", List.of("local"),
                "internal", List.of("local"),
                "confidential", List.of("local"),
                "restricted", List.of("local"));
        return new Policy(List.of(new DataClassGuard(regions)), features, redact, refuse);
    }

    @Test
    void refusesARedactionAStricterClassWouldDrop() {
        var policy = guarded(Map.of(), Map.of(Detector.EMAIL, List.of("internal", "confidential")), Map.of());

        assertThatThrownBy(() -> tenantsOn(policy, Map.of("support-bot", tenantOf("confidential"))))
                .hasMessage("policies.default.redact.email lists confidential but not restricted, so"
                        + " tenants.support-bot could avoid it by asking for restricted");
    }

    @Test
    void namesTheFirstStricterClassARedactionLeavesOut() {
        var policy = guarded(Map.of(), Map.of(Detector.EMAIL, List.of("public", "restricted")), Map.of());

        assertThatThrownBy(() -> tenantsOn(policy, Map.of("support-bot", tenantOf("public"))))
                .hasMessage("policies.default.redact.email lists public but not internal, so"
                        + " tenants.support-bot could avoid it by asking for internal");
    }

    @Test
    void acceptsARedactionGapOnlyBelowTheTenantsClass() {
        var policy = guarded(Map.of(), Map.of(Detector.EMAIL, List.of("confidential", "restricted")), Map.of());

        assertThat(tenantsOn(policy, Map.of("support-bot", tenantOf("confidential")))
                        .tenants())
                .containsKey("support-bot");
    }

    @Test
    void acceptsARedactionListedForEveryReachableClass() {
        var policy =
                guarded(Map.of(), Map.of(Detector.EMAIL, List.of("internal", "confidential", "restricted")), Map.of());

        assertThat(tenantsOn(policy, Map.of("support-bot", tenantOf("internal")))
                        .tenants())
                .containsKey("support-bot");
    }

    @Test
    void acceptsARedactionListedOnlyForTheStrictestClass() {
        var policy = guarded(Map.of(), Map.of(Detector.EMAIL, List.of("restricted")), Map.of());

        assertThat(tenantsOn(policy, Map.of("support-bot", tenantOf("internal")))
                        .tenants())
                .containsKey("support-bot");
    }

    @Test
    void refusesARefusalAStricterClassWouldDrop() {
        var policy = guarded(Map.of(), Map.of(), Map.of(Detector.SECRET, List.of("public", "internal")));

        assertThatThrownBy(() -> tenantsOn(policy, Map.of("support-bot", tenantOf("internal"))))
                .hasMessage("policies.default.refuse.secret lists internal but not confidential, so"
                        + " tenants.support-bot could avoid it by asking for confidential");
    }

    @Test
    void acceptsARefusalGapOnlyBelowTheTenantsClass() {
        var policy =
                guarded(Map.of(), Map.of(), Map.of(Detector.SECRET, List.of("internal", "confidential", "restricted")));

        assertThat(tenantsOn(policy, Map.of("support-bot", tenantOf("internal")))
                        .tenants())
                .containsKey("support-bot");
    }

    @Test
    void reportsARedactionGapBeforeARefusalGapAndEmailBeforeCard() {
        var policy = guarded(
                Map.of(),
                Map.of(Detector.EMAIL, List.of("public"), Detector.CARD, List.of("public")),
                Map.of(Detector.SECRET, List.of("public")));

        assertThatThrownBy(() -> tenantsOn(policy, Map.of("support-bot", tenantOf("public"))))
                .hasMessage("policies.default.redact.email lists public but not internal, so"
                        + " tenants.support-bot could avoid it by asking for internal");
    }

    @Test
    void refusesAFeatureAStricterClassWouldUnlock() {
        var policy = guarded(Map.of(Feature.WEB_SEARCH, List.of("internal")), Map.of(), Map.of());

        assertThatThrownBy(() -> tenantsOn(policy, Map.of("my-app", tenantOf("public"))))
                .hasMessage("policies.default.features.web-search lists internal but not public, so"
                        + " tenants.my-app could gain it by asking for internal");
    }

    @Test
    void namesTheFirstLooserClassAFeatureLeavesOut() {
        var policy = guarded(Map.of(Feature.REMOTE_IMAGES, List.of("restricted")), Map.of(), Map.of());

        assertThatThrownBy(() -> tenantsOn(policy, Map.of("my-app", tenantOf("internal"))))
                .hasMessage("policies.default.features.remote-images lists restricted but not internal, so"
                        + " tenants.my-app could gain it by asking for restricted");
    }

    @Test
    void refusesAFeatureGapBetweenTheTenantsClassAndTheAllowedOne() {
        var policy = guarded(Map.of(Feature.REMOTE_IMAGES, List.of("public", "confidential")), Map.of(), Map.of());

        assertThatThrownBy(() -> tenantsOn(policy, Map.of("my-app", tenantOf("public"))))
                .hasMessage("policies.default.features.remote-images lists confidential but not internal, so"
                        + " tenants.my-app could gain it by asking for confidential");
    }

    @Test
    void acceptsAFeatureThatStartsAtTheTenantsClass() {
        var policy = guarded(Map.of(Feature.WEB_SEARCH, List.of("internal")), Map.of(), Map.of());

        assertThat(tenantsOn(policy, Map.of("my-app", tenantOf("internal"))).tenants())
                .containsKey("my-app");
    }

    @Test
    void acceptsAFeatureAllowedOnlyBelowTheTenantsClass() {
        var policy = guarded(Map.of(Feature.WEB_SEARCH, List.of("public", "internal")), Map.of(), Map.of());

        assertThat(tenantsOn(policy, Map.of("my-app", tenantOf("confidential"))).tenants())
                .containsKey("my-app");
    }

    @Test
    void acceptsAFeatureAllowedForNoClass() {
        var policy = guarded(Map.of(Feature.WEB_SEARCH, List.of()), Map.of(), Map.of());

        assertThat(tenantsOn(policy, Map.of("my-app", tenantOf("public"))).tenants())
                .containsKey("my-app");
    }

    @Test
    void reportsTheFirstFeatureInAFixedOrder() {
        var policy = guarded(
                Map.of(Feature.WEB_SEARCH, List.of("internal"), Feature.REMOTE_IMAGES, List.of("internal")),
                Map.of(),
                Map.of());

        assertThatThrownBy(() -> tenantsOn(policy, Map.of("my-app", tenantOf("public"))))
                .hasMessage("policies.default.features.remote-images lists internal but not public, so"
                        + " tenants.my-app could gain it by asking for internal");
    }

    @Test
    void namesTheTenantThatMakesAPolicyInvalid() {
        var policy = guarded(Map.of(), Map.of(Detector.EMAIL, List.of("internal", "restricted")), Map.of());
        var tenants = Map.of("careful", tenantOf("restricted"), "casual", tenantOf("internal"));

        assertThatThrownBy(() -> tenantsOn(policy, tenants))
                .hasMessage("policies.default.redact.email lists internal but not confidential, so"
                        + " tenants.casual could avoid it by asking for confidential");
    }

    @Test
    void reportsTheFirstTenantByNameWhenSeveralMakeAPolicyInvalid() {
        var policy = guarded(Map.of(), Map.of(Detector.EMAIL, List.of("public")), Map.of());
        var tenants = Map.of("zeta", tenantOf("public"), "alpha", tenantOf("public"));

        assertThatThrownBy(() -> tenantsOn(policy, tenants))
                .hasMessage("policies.default.redact.email lists public but not internal, so"
                        + " tenants.alpha could avoid it by asking for internal");
    }

    @Test
    void checksTheTenantsOwnPolicyNotTheDefault() {
        var lax = guarded(Map.of(), Map.of(Detector.EMAIL, List.of("public")), Map.of());
        var tenants = Map.of("support-bot", new Tenant(List.of("qwen3"), "public", "tidy", null));
        var policies = Map.of(GatewayConfig.DEFAULT_POLICY, lax, "tidy", guarded(Map.of(), Map.of(), Map.of()));

        assertThat(config(FOUR_CLASSES, Map.of("ollama", OLLAMA, "anthropic", ANTHROPIC), MODELS, tenants, policies)
                        .tenants())
                .containsKey("support-bot");
    }

    @Test
    void leavesATenantWithoutADataClassAlone() {
        var loaded = config(
                List.of(),
                Map.of("ollama", OLLAMA, "anthropic", ANTHROPIC),
                MODELS,
                Map.of("support-bot", new Tenant(List.of("qwen3"), null, null, null)),
                Map.of(GatewayConfig.DEFAULT_POLICY, Policy.NONE));

        assertThat(loaded.tenants()).containsKey("support-bot");
    }

    @Test
    void admitsWithTheDetectorsForTheRequestsDataClass() {
        Policy scanning = new Policy(
                STRICT.guards(),
                Map.of(),
                Map.of(Detector.EMAIL, List.of("internal", "confidential"), Detector.CARD, List.of("confidential")),
                Map.of(Detector.SECRET, List.of("public", "internal", "confidential")));
        GatewayConfig scanned = config(
                Map.of("ollama", OLLAMA, "anthropic", ANTHROPIC),
                Map.of("support-bot", new Tenant(List.of("qwen3", "claude-sonnet"), "internal", null, null)),
                Map.of(GatewayConfig.DEFAULT_POLICY, scanning));
        GatewayConfig.Route route = scanned.route("support-bot", "qwen3").orElseThrow();

        Admission internal = scanned.admit("support-bot", route, null, 10, RequestFeatures.NONE);
        Admission confidential = scanned.admit("support-bot", route, "confidential", 10, RequestFeatures.NONE);
        Admission unknown = scanned.admit("support-bot", route, "secret", 10, RequestFeatures.NONE);

        assertThat(internal.redact()).containsExactly(Detector.EMAIL);
        assertThat(internal.refuse()).containsExactly(Detector.SECRET);
        assertThat(internal.scans()).isTrue();
        assertThat(confidential.redact()).containsExactlyInAnyOrder(Detector.EMAIL, Detector.CARD);
        assertThat(unknown.admitted()).isFalse();
        assertThat(unknown.scans()).isFalse();
        assertThat(admit("support-bot", "qwen3", null, 10).scans()).isFalse();
    }

    @Test
    void addsAStepToAnAdmission() {
        Admission admission = admit("support-bot", "qwen3", null, 10);
        Decision denial = Decision.deny(Refusal.POLICY_DENIED, "no");

        Admission after = admission.after(new GuardStep("personal-data", denial, Duration.ofNanos(5)));

        assertThat(after.decision()).isEqualTo(denial);
        assertThat(after.admitted()).isFalse();
        assertThat(after.steps()).extracting(GuardStep::guard).endsWith("data-class", "personal-data");
        assertThat(after.dataClass()).isEqualTo(admission.dataClass());
        assertThat(admission.steps()).hasSize(after.steps().size() - 1);
    }

    @Test
    void appliesThePolicyFeaturesToTheRequest() {
        var images = new RequestFeatures(List.of(), List.of(), Set.of(Feature.REMOTE_IMAGES), List.of());
        var withImages =
                new Policy(STRICT.guards(), Map.of(Feature.REMOTE_IMAGES, List.of("internal")), Map.of(), Map.of());
        var allowing = config(
                Map.of("ollama", OLLAMA, "anthropic", ANTHROPIC),
                Map.of("support-bot", new Tenant(List.of("qwen3"), "internal", null, null)),
                Map.of(GatewayConfig.DEFAULT_POLICY, withImages));
        var route = allowing.route("support-bot", "qwen3").orElseThrow();
        var strictRoute = config.route("support-bot", "qwen3").orElseThrow();

        assertThat(allowing.admit("support-bot", route, null, 10, images).admitted())
                .isTrue();
        assertThat(allowing.admit("support-bot", route, "confidential", 10, images)
                        .admitted())
                .isFalse();
        assertThat(config.admit("support-bot", strictRoute, null, 10, images).admitted())
                .isFalse();
    }

    private GatewayConfig allowingUnread(List<String> dataClasses) {
        var unread = new Policy(STRICT.guards(), Map.of(Feature.UNREAD_ATTACHMENTS, dataClasses), Map.of(), Map.of());
        return config(
                Map.of("ollama", OLLAMA, "anthropic", ANTHROPIC),
                Map.of("support-bot", new Tenant(List.of("qwen3"), "internal", null, null)),
                Map.of(GatewayConfig.DEFAULT_POLICY, unread));
    }

    @Test
    void readsAttachmentsUnlessThePolicyAllowsThemUnread() {
        var allowing = allowingUnread(List.of("internal"));
        var route = allowing.route("support-bot", "qwen3").orElseThrow();

        assertThat(allowing.admit("support-bot", route, null, 10, RequestFeatures.NONE)
                        .readsAttachments())
                .isFalse();
        assertThat(allowing.admit("support-bot", route, "confidential", 10, RequestFeatures.NONE)
                        .readsAttachments())
                .isTrue();
        assertThat(admit("support-bot", "qwen3", null, 10).readsAttachments()).isTrue();
    }

    @Test
    void aRefusedAdmissionDoesNotReadAttachments() {
        assertThat(admit("support-bot", "qwen3", "secret", 10).readsAttachments())
                .isFalse();
    }

    @Test
    void keepsReadingAttachmentsAfterAStep() {
        Admission admission = admit("support-bot", "qwen3", null, 10);
        Decision denial = Decision.deny(Refusal.POLICY_DENIED, "no");

        assertThat(admission
                        .after(new GuardStep("personal-data", denial, Duration.ofNanos(5)))
                        .readsAttachments())
                .isTrue();
    }

    @Test
    void rejectsUnreadAttachmentsAllowedOnlyForAStricterClass() {
        assertThatThrownBy(() -> allowingUnread(List.of("confidential")))
                .hasMessage("policies.default.features.unread-attachments lists confidential but not internal,"
                        + " so tenants.support-bot could gain it by asking for confidential");
    }

    @Test
    void requiresAPriceForEveryAnthropicModelThatMaySearch() {
        var searching =
                new Policy(STRICT.guards(), Map.of(Feature.WEB_SEARCH, List.of("internal")), Map.of(), Map.of());
        var tenants = Map.of("support-bot", new Tenant(List.of("qwen3", "claude-sonnet"), "internal", null, null));
        var anthropicFormat = new Provider(
                WireFormat.ANTHROPIC, URI.create("https://api.example.com"), null, "us", Duration.ofSeconds(30));

        assertThatThrownBy(() -> config(
                        Map.of("ollama", OLLAMA, "anthropic", anthropicFormat),
                        tenants,
                        Map.of(GatewayConfig.DEFAULT_POLICY, searching)))
                .hasMessage("tenants.support-bot may use web search, so models.claude-sonnet needs price.webSearch"
                        + " and maxWebSearches");
        assertThat(config(
                                Map.of("ollama", OLLAMA, "anthropic", ANTHROPIC),
                                tenants,
                                Map.of(GatewayConfig.DEFAULT_POLICY, searching))
                        .tenants())
                .containsKey("support-bot");
    }

    @Test
    void offersWebSearchOnlyWithAPriceAndALimit() {
        var priced = Prices.perMillion("0", "0", "0", "0");
        var withSearch = new ModelPrice(priced.rates(), List.of(), new SearchPrice(Prices.usd("10")));

        assertThat(new Model("p", "u", withSearch, null, 2).offersWebSearch()).isTrue();
        assertThat(new Model("p", "u", withSearch, null, 0).offersWebSearch()).isFalse();
        assertThat(new Model("p", "u", priced, null, 2).offersWebSearch()).isFalse();
        assertThatThrownBy(() -> new Model("p", "u", priced, null, -1))
                .hasMessage("maxWebSearches must not be negative");
    }

    @Test
    void requiresNamedPoliciesToExist() {
        assertThatThrownBy(() -> config(Map.of("support-bot", new Tenant(List.of(), "public", "lenient", null))))
                .hasMessage("tenants.support-bot.policy: no policy named 'lenient'");
    }

    @Test
    void checksTheDataClassesAGuardNames() {
        var guard = new DataClassGuard(Map.of("secret", List.of("local")));
        var policies = Map.of("p", new Policy(List.of(guard)));
        assertThatThrownBy(() -> config(DATA_CLASSES, Map.of(), Map.of(), Map.of(), policies))
                .hasMessage("policies.p: the data-class guard names an unknown data class 'secret'");
        var badName = List.of("top secret");
        assertThatThrownBy(() -> config(badName, Map.of(), Map.of(), Map.of(), Map.of()))
                .hasMessageStartingWith("data class 'top secret' must start with a letter or digit");
        var repeated = List.of("public", "public");
        assertThatThrownBy(() -> config(repeated, Map.of(), Map.of(), Map.of(), Map.of()))
                .hasMessage("dataClasses must not repeat a data class");
    }

    @Test
    void requiresAnOutputCapOnEveryModelOfATenantWithABudget() {
        var budget = new Budget(Prices.usd("10"), Period.MONTHLY);
        var tenants = Map.of("support-bot", new Tenant(List.of("qwen3", "llama"), "public", null, budget));

        assertThatThrownBy(() -> config(tenants))
                .hasMessage("tenants.support-bot.budget needs models.llama.maxOutputTokens, so that the most a call"
                        + " can cost is known");
    }

    private static GatewayConfig withFallback(Model model, Map<String, Tenant> tenants) {
        Map<String, Model> models = new HashMap<>(MODELS);
        models.put("sturdy", model);
        return config(
                DATA_CLASSES,
                Map.of("ollama", OLLAMA, "anthropic", ANTHROPIC, "messages", MESSAGES),
                models,
                tenants,
                Map.of(GatewayConfig.DEFAULT_POLICY, STRICT));
    }

    private static Model sturdy(String... fallback) {
        return new Model("ollama", "qwen3:32b", FREE, OUTPUT, 0, null, List.of(fallback));
    }

    @Test
    void routesToAModelsFallbacksInOrder() {
        Model sturdy = sturdy("claude-sonnet", "qwen3");
        GatewayConfig config = withFallback(sturdy, Map.of());

        assertThat(config.fallbacks(new GatewayConfig.Route("sturdy", sturdy, "ollama", OLLAMA)))
                .containsExactly(
                        new GatewayConfig.Route(
                                "claude-sonnet",
                                new Model("anthropic", "claude-sonnet-4-5", FREE, OUTPUT),
                                "anthropic",
                                ANTHROPIC),
                        new GatewayConfig.Route("qwen3", QWEN, "ollama", OLLAMA));
        assertThat(this.config.fallbacks(
                        this.config.route("support-bot", "qwen3").orElseThrow()))
                .isEmpty();
    }

    @Test
    void checksTheModelsAFallbackNames() {
        assertThatThrownBy(() -> withFallback(sturdy("gpt-5"), Map.of()))
                .hasMessage("models.sturdy.fallback: no model named 'gpt-5'");
        assertThatThrownBy(() -> withFallback(sturdy("sturdy"), Map.of()))
                .hasMessage("models.sturdy.fallback must not name the model itself");
        assertThatThrownBy(() -> withFallback(sturdy("qwen3", "qwen3"), Map.of()))
                .hasMessage("models.sturdy.fallback names 'qwen3' more than once");
        assertThatThrownBy(() -> withFallback(
                        new Model("messages", "claude-sonnet-4-5", FREE, OUTPUT, 0, null, List.of("qwen3")), Map.of()))
                .hasMessage("models.sturdy.fallback: 'qwen3' uses the openai format and 'sturdy' the anthropic"
                        + " format, and Fennas does not translate between them");
    }

    @Test
    void holdsAFallbackToWhatTheTenantRequiresOfItsModels() {
        var budget = new Budget(Prices.usd("10"), Period.MONTHLY);
        var tenants = Map.of("support-bot", new Tenant(List.of("sturdy"), "public", null, budget));

        assertThatThrownBy(() -> withFallback(sturdy("llama"), tenants))
                .hasMessage("tenants.support-bot.budget needs models.llama.maxOutputTokens, so that the most a call"
                        + " can cost is known");
        assertThat(withFallback(sturdy("qwen3"), tenants).tenants()).containsKey("support-bot");
    }

    @Test
    void isImmutable() {
        assertThat(config.tenants().values())
                .allSatisfy(tenant -> assertThat(tenant.models()).isUnmodifiable());
        assertThat(config.models()).isUnmodifiable();
        assertThat(config.dataClasses()).isUnmodifiable();
    }
}
