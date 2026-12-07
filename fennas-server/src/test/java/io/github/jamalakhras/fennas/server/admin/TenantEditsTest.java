package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.config.GatewayConfig;
import io.github.jamalakhras.fennas.core.config.InvalidConfigException;
import io.github.jamalakhras.fennas.core.config.Tenant;
import io.github.jamalakhras.fennas.core.limit.Limits;
import io.github.jamalakhras.fennas.gateway.ConfigOperation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class TenantEditsTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tenant(Map<String, Object> document, String name) {
        Map<String, Object> tenants = (Map<String, Object>) Objects.requireNonNull(document.get("tenants"));
        return (Map<String, Object>) Objects.requireNonNull(tenants.get(name));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> limitsOf(Map<String, Object> document, String name) {
        return (Map<String, Object>)
                Objects.requireNonNull(tenant(document, name).get("limits"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> tenantsOf(Map<String, Object> document) {
        return (Map<String, Object>) Objects.requireNonNull(document.get("tenants"));
    }

    private static Map<String, Object> apply(ConfigOperation operation) {
        return operation.change().apply(SampleConfig.document());
    }

    private static Tenant tenantOf(GatewayConfig config, String name) {
        return Objects.requireNonNull(config.tenants().get(name));
    }

    private static GatewayConfig read(ConfigOperation operation) {
        return SampleConfig.read(apply(operation));
    }

    private static List<String> keysOf(Map<String, Object> map) {
        return new ArrayList<>(map.keySet());
    }

    @Test
    void theSampleConfigIsValid() {
        GatewayConfig config = SampleConfig.read(SampleConfig.document());

        assertThat(config.tenants()).containsOnlyKeys("app", "paid", "open", "research");
    }

    @Test
    void choosesATenantsModelsAndKeepsTheRest() {
        ConfigOperation operation = TenantEdits.models("app", Arrays.asList("small", "bare"));

        Map<String, Object> changed = apply(operation);

        assertThat(tenant(changed, "app")).containsEntry("models", List.of("small", "bare"));
        assertThat(keysOf(tenant(changed, "app"))).containsExactly("models", "dataClass");
        assertThat(keysOf(changed)).isEqualTo(keysOf(SampleConfig.document()));
        assertThat(tenant(changed, "paid")).isEqualTo(tenant(SampleConfig.document(), "paid"));
        assertThat(operation.name()).isEqualTo("tenant-models");
        assertThat(operation.path()).isEqualTo("tenants.app.models");
    }

    @Test
    void keepsAnEmptyListOfModels() {
        Map<String, Object> changed = apply(TenantEdits.models("app", List.of()));

        assertThat(tenant(changed, "app")).containsEntry("models", List.of());
        assertThat(tenantOf(read(TenantEdits.models("app", List.of())), "app").models())
                .isEmpty();
    }

    @Test
    void refusesAListOfModelsThatIsNotAList() {
        assertThatThrownBy(() -> TenantEdits.models("app", null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("models must be a list of at most 200 items");
        assertThatThrownBy(() -> TenantEdits.models("app", Arrays.asList("small", null)))
                .isInstanceOf(ConfigEdits.BadEdit.class);
        assertThatThrownBy(() -> TenantEdits.models("app", Arrays.asList(new String[201])))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("models must be a list of at most 200 items");
    }

    @Test
    void refusesAnUnknownModelThroughTheReader() {
        assertThatThrownBy(() -> read(TenantEdits.models("app", List.of("nope"))))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("no model named");
    }

    @Test
    void setsATenantsPolicy() {
        ConfigOperation operation = TenantEdits.policy("app", "loose");

        Map<String, Object> changed = apply(operation);

        assertThat(tenant(changed, "app")).containsEntry("policy", "loose");
        assertThat(keysOf(tenant(changed, "app"))).containsExactly("models", "dataClass", "policy");
        assertThat(operation.name()).isEqualTo("tenant-policy");
        assertThat(operation.path()).isEqualTo("tenants.app.policy");
    }

    @Test
    void refusesAMissingPolicyAndAnUnknownOne() {
        assertThatThrownBy(() -> TenantEdits.policy("app", " "))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("policy is required");
        assertThatThrownBy(() -> TenantEdits.policy("app", "x".repeat(201)))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("policy must be at most 200 characters");
        assertThatThrownBy(() -> read(TenantEdits.policy("app", "nope")))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("no policy named");
    }

    @Test
    void refusesToMoveATenantToAPolicyThatIsStricterThanItsClass() {
        assertThatThrownBy(() -> read(TenantEdits.policy("open", "default")))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("tenants.open could gain it by asking for internal");
    }

    @Test
    void setsAndRemovesATenantsDataClass() {
        ConfigOperation operation = TenantEdits.dataClass("paid", "confidential");

        Map<String, Object> changed = apply(operation);

        assertThat(tenant(changed, "paid")).containsEntry("dataClass", "confidential");
        assertThat(keysOf(tenant(changed, "paid"))).containsExactly("models", "dataClass", "budget");
        assertThat(operation.name()).isEqualTo("tenant-data-class");
        assertThat(operation.path()).isEqualTo("tenants.paid.dataClass");
        assertThat(tenant(apply(TenantEdits.dataClass("paid", null)), "paid")).doesNotContainKey("dataClass");
    }

    @Test
    void refusesADataClassThatIsTooLong() {
        assertThatThrownBy(() -> TenantEdits.dataClass("app", "x".repeat(201)))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("dataClass must be at most 200 characters");
    }

    @Test
    void refusesADataClassThatCouldGainAFeature() {
        assertThatThrownBy(() -> read(TenantEdits.dataClass("app", "public")))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("policies.default.features.remote-images lists internal but not public,"
                        + " so tenants.app could gain it by asking for internal");
    }

    @Test
    void setsRateLimitsInOrderAndOnlyTheOnesGiven() {
        ConfigOperation operation = TenantEdits.limits("app", 60L, null, 4L);

        Map<String, Object> changed = apply(operation);

        Map<String, Object> limits = limitsOf(changed, "app");
        assertThat(keysOf(limits)).containsExactly("requestsPerMinute", "concurrent");
        assertThat(limits.get("requestsPerMinute")).isEqualTo(60L);
        assertThat(limits.get("concurrent")).isEqualTo(4L);
        assertThat(operation.name()).isEqualTo("tenant-limits");
        assertThat(operation.path()).isEqualTo("tenants.app.limits");
        assertThat(tenantOf(read(operation), "app").limits()).isEqualTo(new Limits(60L, null, 4L));
    }

    @Test
    void removesTheLimitsWhenAllAreNull() {
        Map<String, Object> limited = apply(TenantEdits.limits("app", 60L, 1000L, 4L));

        Map<String, Object> changed =
                TenantEdits.limits("app", null, null, null).change().apply(limited);

        assertThat(tenant(changed, "app")).doesNotContainKey("limits");
        assertThat(tenantOf(SampleConfig.read(changed), "app").limits()).isEqualTo(Limits.NONE);
    }

    @Test
    void refusesALimitOfZeroThroughTheReader() {
        assertThatThrownBy(() -> read(TenantEdits.limits("app", 0L, null, null)))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("must be positive");
    }

    @Test
    void removesATenantsBudget() {
        ConfigOperation operation = TenantEdits.removeBudget("paid");

        Map<String, Object> changed = apply(operation);

        assertThat(tenant(changed, "paid")).doesNotContainKey("budget");
        assertThat(operation.name()).isEqualTo("tenant-budget-remove");
        assertThat(operation.path()).isEqualTo("tenants.paid.budget");
        assertThat(tenantOf(read(operation), "paid").budget()).isNull();
    }

    @Test
    void showsCostsWhenTrueAndRemovesTheKeyWhenFalse() {
        ConfigOperation operation = TenantEdits.showCosts("app", true);

        Map<String, Object> shown = apply(operation);

        assertThat(tenant(shown, "app")).containsEntry("showCosts", true);
        assertThat(operation.name()).isEqualTo("tenant-show-costs");
        assertThat(operation.path()).isEqualTo("tenants.app.showCosts");
        assertThat(tenant(TenantEdits.showCosts("app", false).change().apply(shown), "app"))
                .doesNotContainKey("showCosts");
        assertThatThrownBy(() -> TenantEdits.showCosts("app", null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("showCosts is required");
    }

    @Test
    void setsAndRemovesAUserHeader() {
        ConfigOperation operation = TenantEdits.userHeader("app", "X-User");

        Map<String, Object> changed = apply(operation);

        assertThat(tenant(changed, "app")).containsEntry("userHeader", "X-User");
        assertThat(operation.name()).isEqualTo("tenant-user-header");
        assertThat(operation.path()).isEqualTo("tenants.app.userHeader");
        assertThat(tenant(TenantEdits.userHeader("app", null).change().apply(changed), "app"))
                .doesNotContainKey("userHeader");
    }

    @Test
    void leavesTheNameOfTheHeaderAndTheAuditTrailToTheReader() {
        assertThatThrownBy(() -> read(TenantEdits.userHeader("app", "bad header")))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("userHeader must be a header name");
        assertThatThrownBy(() -> read(TenantEdits.userHeader("app", "X-User")))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("needs the audit trail");
    }

    @Test
    void doesNotFindAMissingTenant() {
        List<ConfigOperation> operations = List.of(
                TenantEdits.models("nobody", List.of()),
                TenantEdits.policy("nobody", "default"),
                TenantEdits.dataClass("nobody", null),
                TenantEdits.limits("nobody", null, null, null),
                TenantEdits.removeBudget("nobody"),
                TenantEdits.showCosts("nobody", true),
                TenantEdits.userHeader("nobody", null));

        for (ConfigOperation operation : operations) {
            assertThatThrownBy(() -> apply(operation))
                    .as(operation.name())
                    .isInstanceOf(ConfigEdits.NotFound.class)
                    .hasMessage("No tenant named 'nobody'");
        }
    }

    @Test
    void leavesTheDocumentItWasGiven() {
        Map<String, Object> original = SampleConfig.document();

        List<Map<String, Object>> changed = List.of(
                TenantEdits.models("app", List.of("bare")).change().apply(original),
                TenantEdits.limits("app", 1L, 2L, 3L).change().apply(original),
                TenantEdits.removeBudget("paid").change().apply(original));

        assertThat(changed).doesNotContain(original);
        assertThat(original).isEqualTo(SampleConfig.document());
    }

    @Test
    void addsATenantAfterTheOthersWithItsModelsFirst() {
        ConfigOperation operation = TenantEdits.add("newbie", List.of("small"), "internal", "loose");

        Map<String, Object> changed = apply(operation);

        assertThat(keysOf(tenantsOf(changed))).containsExactly("app", "paid", "open", "research", "newbie");
        assertThat(keysOf(tenant(changed, "newbie"))).containsExactly("models", "dataClass", "policy");
        assertThat(tenant(changed, "newbie")).containsEntry("models", List.of("small"));
        assertThat(operation.name()).isEqualTo("tenant-add");
        assertThat(operation.path()).isEqualTo("tenants.newbie");
        assertThat(tenantOf(read(operation), "newbie").dataClass()).isEqualTo("internal");
    }

    @Test
    void leavesOutADataClassAndAPolicyThatAreNotGiven() {
        Map<String, Object> changed = apply(TenantEdits.add("newbie", List.of(), null, null));

        assertThat(tenant(changed, "newbie")).containsOnlyKeys("models");
    }

    @Test
    void doesNotAddATenantWhoseNameIsTaken() {
        assertThatThrownBy(() -> apply(TenantEdits.add("app", List.of("small"), "internal", null)))
                .isInstanceOfSatisfying(
                        ConfigEdits.Conflict.class, e -> assertThat(e.code()).isEqualTo("already_exists"))
                .hasMessage("A tenant named 'app' already exists");
    }

    @Test
    void refusesABlankNameAndALongOne() {
        assertThatThrownBy(() -> TenantEdits.add(" ", List.of(), null, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("name is required");
        assertThatThrownBy(() -> TenantEdits.add("x".repeat(201), List.of(), null, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("name must be at most 200 characters");
    }

    @Test
    void leavesTheRulesOfANameAndTheDataClassToTheReader() {
        assertThatThrownBy(() -> read(TenantEdits.add("two words", List.of("small"), "internal", null)))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("letters, digits");
        assertThatThrownBy(() -> read(TenantEdits.add("newbie", List.of("small"), null, null)))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("dataClass is required");
    }

    @Test
    void removesATenantWithoutKeys() {
        ConfigOperation operation = TenantEdits.remove("paid");

        Map<String, Object> changed = apply(operation);

        assertThat(keysOf(tenantsOf(changed))).containsExactly("app", "open", "research");
        assertThat(operation.name()).isEqualTo("tenant-remove");
        assertThat(operation.path()).isEqualTo("tenants.paid");
        assertThat(read(operation).tenants()).doesNotContainKey("paid");
    }

    @Test
    void doesNotRemoveATenantThatStillHasKeys() {
        assertThatThrownBy(() -> apply(TenantEdits.remove("app")))
                .isInstanceOfSatisfying(
                        ConfigEdits.Conflict.class, e -> assertThat(e.code()).isEqualTo("in_use"))
                .hasMessage("Tenant 'app' still has 1 key. Revoke them first");
    }

    @Test
    void countsTheKeysOfATenantThatHasSeveral() {
        Map<String, Object> document = SampleConfig.document();
        List<Object> keys = ConfigEdits.listOf(document.get("keys"));
        keys.add(keys.getFirst());
        document.put("keys", keys);

        assertThatThrownBy(() -> TenantEdits.remove("app").change().apply(document))
                .hasMessage("Tenant 'app' still has 2 keys. Revoke them first");
    }

    @Test
    void doesNotFindATenantToRemove() {
        assertThatThrownBy(() -> apply(TenantEdits.remove("nobody")))
                .isInstanceOf(ConfigEdits.NotFound.class)
                .hasMessage("No tenant named 'nobody'");
    }
}
