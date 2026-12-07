package io.github.jamalakhras.fennas.server.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jamalakhras.fennas.core.config.GatewayConfig;
import io.github.jamalakhras.fennas.core.config.InvalidConfigException;
import io.github.jamalakhras.fennas.core.policy.Policy;
import io.github.jamalakhras.fennas.gateway.ConfigOperation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class PolicyEditsTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> policy(Map<String, Object> document, String name) {
        Map<String, Object> policies = (Map<String, Object>) Objects.requireNonNull(document.get("policies"));
        return (Map<String, Object>) Objects.requireNonNull(policies.get(name));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> guards(Map<String, Object> document, String name) {
        return (List<Map<String, Object>>)
                Objects.requireNonNull(policy(document, name).get("guards"));
    }

    private static Map<String, Object> apply(ConfigOperation operation) {
        return operation.change().apply(SampleConfig.document());
    }

    private static GatewayConfig read(ConfigOperation operation) {
        return SampleConfig.read(apply(operation));
    }

    private static Policy policyOf(GatewayConfig config, String name) {
        return Objects.requireNonNull(config.policies().get(name));
    }

    private static List<String> keysOf(Map<String, Object> map) {
        return new ArrayList<>(map.keySet());
    }

    private static ConfigOperation addGuard(String policy, @Nullable String type, @Nullable String mode) {
        return PolicyEdits.addGuard(policy, type, mode, null, null, List.of("shell"), null);
    }

    private static ConfigOperation settings(int index, @Nullable String type, @Nullable Long maxBytes) {
        return PolicyEdits.guardSettings("default", index, type, null, maxBytes, null, null, null);
    }

    @Test
    void replacesTheMaxBytesOfARequestSizeGuard() {
        ConfigOperation operation = settings(0, "request-size", 10L);

        Map<String, Object> changed = apply(operation);

        assertThat(guards(changed, "default").getFirst()).containsEntry("type", "request-size");
        assertThat(guards(changed, "default").getFirst()).containsEntry("maxBytes", 10L);
        assertThat(guards(changed, "default")).hasSize(3);
        assertThat(operation.name()).isEqualTo("guard-settings");
        assertThat(operation.path()).isEqualTo("policies.default.guards[0]");
    }

    @Test
    void replacesTheRegionsOfADataClassGuardInTheOrderGiven() {
        Map<String, @Nullable List<@Nullable String>> regions = new LinkedHashMap<>();
        regions.put("confidential", List.of("local"));
        regions.put("public", List.of("local", "us"));
        regions.put("internal", List.of("local"));

        Map<String, Object> changed =
                apply(PolicyEdits.guardSettings("loose", 0, "data-class", null, null, regions, null, null));

        Map<String, Object> guard = guards(changed, "loose").getFirst();
        assertThat(keysOf(guard)).containsExactly("type", "regions");
        assertThat(guard.get("regions")).isEqualTo(regions);
        assertThat(keysOf(castMap(Objects.requireNonNull(guard.get("regions")))))
                .containsExactly("confidential", "public", "internal");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }

    @Test
    void replacesTheAllowAndRefuseListsOfAToolNamesGuard() {
        ConfigOperation operation =
                PolicyEdits.guardSettings("default", 1, "tool-names", null, null, null, List.of("search"), List.of());

        Map<String, Object> guard = guards(apply(operation), "default").get(1);

        assertThat(keysOf(guard)).containsExactly("type", "allow");
        assertThat(guard).containsEntry("allow", List.of("search"));
    }

    @Test
    void keepsTheModeLineOfAGuardWhoseSettingsChange() {
        Map<String, Object> monitored =
                ConfigEdits.guardMode("default", 0, "monitor").change().apply(SampleConfig.document());

        Map<String, Object> changed = settings(0, "request-size", 5L).change().apply(monitored);

        Map<String, Object> guard = guards(changed, "default").getFirst();
        assertThat(keysOf(guard)).containsExactly("type", "maxBytes", "mode");
        assertThat(guard).containsEntry("mode", "monitor").containsEntry("maxBytes", 5L);
    }

    @Test
    void doesNotAddAModeLineToAGuardThatHadNone() {
        Map<String, Object> guard =
                guards(apply(settings(0, "request-size", 5L)), "default").getFirst();

        assertThat(guard).doesNotContainKey("mode");
    }

    @Test
    void addsAGuardAfterTheOthersAndWritesTheModeOnlyForMonitor() {
        ConfigOperation operation = addGuard("default", "tool-names", "monitor");

        Map<String, Object> monitored = apply(operation);
        Map<String, Object> enforced = apply(addGuard("default", "tool-names", "enforce"));
        Map<String, Object> unsaid = apply(addGuard("default", "tool-names", null));

        assertThat(guards(monitored, "default")).hasSize(4);
        Map<String, Object> guard = guards(monitored, "default").getLast();
        assertThat(keysOf(guard)).containsExactly("type", "allow", "mode");
        assertThat(guard).containsEntry("mode", "monitor").containsEntry("allow", List.of("shell"));
        assertThat(guards(enforced, "default").getLast()).doesNotContainKey("mode");
        assertThat(guards(unsaid, "default").getLast()).doesNotContainKey("mode");
        assertThat(operation.name()).isEqualTo("guard-add");
        assertThat(operation.path()).isEqualTo("policies.default.guards");
        assertThat(policyOf(read(operation), "default").guards()).hasSize(4);
    }

    @Test
    void addsTheFirstGuardToAPolicyWithNone() {
        Map<String, Object> document = SampleConfig.document();
        Map<String, Object> policies = ConfigEdits.mapOf(document.get("policies"));
        policies.put("empty", new LinkedHashMap<>());
        document.put("policies", policies);

        Map<String, Object> changed = PolicyEdits.addGuard("empty", "request-size", null, 9L, null, null, null)
                .change()
                .apply(document);

        assertThat(guards(changed, "empty")).containsExactly(Map.of("type", "request-size", "maxBytes", 9L));
    }

    @Test
    void removesAGuardAndKeepsTheOthersInOrder() {
        ConfigOperation operation = PolicyEdits.removeGuard("default", 1);

        Map<String, Object> changed = apply(operation);

        assertThat(guards(changed, "default").stream().map(guard -> guard.get("type")))
                .containsExactly("request-size", "data-class");
        assertThat(operation.name()).isEqualTo("guard-remove");
        assertThat(operation.path()).isEqualTo("policies.default.guards[1]");
        assertThat(policyOf(read(operation), "default").guards()).hasSize(2);
    }

    @Test
    void removesTheGuardsKeyWhenTheLastGuardGoes() {
        Map<String, Object> changed = apply(PolicyEdits.removeGuard("loose", 0));

        assertThat(policy(changed, "loose")).doesNotContainKey("guards");
    }

    @Test
    void refusesTheTypeAndTheModeAndTheFieldsOfABadBody() {
        assertThatThrownBy(() -> settings(0, "nope", 1L))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("type must be one of request-size, data-class, tool-names, was nope");
        assertThatThrownBy(() -> settings(0, null, 1L))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("type must be one of request-size, data-class, tool-names, was null");
        assertThatThrownBy(
                        () -> PolicyEdits.guardSettings("default", 0, "request-size", "monitor", 1L, null, null, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("mode is changed with PUT /policies/{policy}/guards/{index}/mode");
        assertThatThrownBy(() -> addGuard("default", "tool-names", "off"))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("mode must be enforce or monitor, was off");
    }

    @Test
    void refusesAFieldThatDoesNotBelongToTheType() {
        assertThatThrownBy(() -> PolicyEdits.addGuard("default", "request-size", null, 1L, Map.of(), null, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("regions does not belong to a request-size guard");
        assertThatThrownBy(() -> PolicyEdits.addGuard("default", "data-class", null, 1L, Map.of(), null, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("maxBytes does not belong to a data-class guard");
        assertThatCode(() -> PolicyEdits.addGuard("default", "tool-names", null, null, null, null, List.of()))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> PolicyEdits.addGuard("default", "tool-names", null, 1L, null, null, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("maxBytes does not belong to a tool-names guard");
        assertThatThrownBy(() -> PolicyEdits.addGuard("default", "request-size", null, 1L, null, List.of(), null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("allow does not belong to a request-size guard");
    }

    @Test
    void requiresWhatTheTypeNeeds() {
        assertThatThrownBy(() -> PolicyEdits.addGuard("default", "request-size", null, null, null, null, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("maxBytes is required for a request-size guard");
        assertThatThrownBy(() -> PolicyEdits.addGuard("default", "data-class", null, null, null, null, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("regions is required for a data-class guard");
    }

    @Test
    void checksEachListOfTextInTheBody() {
        Map<String, @Nullable List<@Nullable String>> regions = new LinkedHashMap<>();
        regions.put("public", Arrays.asList("local", null));
        List<@Nullable String> tooLong = Arrays.asList(new String[201]);

        assertThatThrownBy(() -> PolicyEdits.addGuard("default", "data-class", null, null, regions, null, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("regions.public must be a list of at most 200 items");
        assertThatThrownBy(() -> PolicyEdits.addGuard("default", "tool-names", null, null, null, tooLong, null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("allow must be a list of at most 200 items");
    }

    @Test
    void refusesAGuardTypeThatIsNotTheGuardsOwn() {
        assertThatThrownBy(() -> apply(settings(1, "request-size", 1L)))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("Guard 1 of policy 'default' is a tool-names guard, not a request-size guard");
    }

    @Test
    void doesNotFindAMissingPolicyOrGuard() {
        assertThatThrownBy(() -> apply(PolicyEdits.removeGuard("nobody", 0)))
                .isInstanceOf(ConfigEdits.NotFound.class)
                .hasMessage("No policy named 'nobody'");
        assertThatThrownBy(() -> apply(addGuard("nobody", "tool-names", null)))
                .isInstanceOf(ConfigEdits.NotFound.class)
                .hasMessage("No policy named 'nobody'");
        assertThatThrownBy(() -> apply(PolicyEdits.removeGuard("default", 9)))
                .isInstanceOf(ConfigEdits.NotFound.class)
                .hasMessage("Policy 'default' has no guard 9");
        assertThatThrownBy(() -> apply(settings(9, "request-size", 1L)))
                .isInstanceOf(ConfigEdits.NotFound.class)
                .hasMessage("Policy 'default' has no guard 9");
        assertThatThrownBy(() -> apply(PolicyEdits.removeGuard("default", -1)))
                .isInstanceOf(ConfigEdits.NotFound.class);
    }

    @Test
    void leavesAMaxBytesOfZeroToTheReader() {
        assertThatThrownBy(() -> read(settings(0, "request-size", 0L)))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("maxBytes must be positive");
    }

    @Test
    void leavesAnUnknownDataClassInRegionsToTheReader() {
        Map<String, @Nullable List<@Nullable String>> regions = Map.of("secret", List.of("local"));

        assertThatThrownBy(() ->
                        read(PolicyEdits.guardSettings("loose", 0, "data-class", null, null, regions, null, null)))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("unknown data class");
    }

    @Test
    void leavesAToolNamesGuardWithNothingInItToTheReader() {
        assertThatThrownBy(() -> read(PolicyEdits.addGuard("default", "tool-names", null, null, null, null, List.of())))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("needs allow, refuse or both");
    }

    @Test
    void refusesToRemoveTheGuardThatEnforcesATenantsDataClass() {
        assertThatThrownBy(() -> read(PolicyEdits.removeGuard("default", 2)))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("has no data-class guard, so data class 'internal' would not be enforced");
    }

    @Test
    void acceptsRemovingTheRequestSizeGuard() {
        assertThat(policyOf(read(PolicyEdits.removeGuard("default", 0)), "default")
                        .guards())
                .hasSize(2);
    }

    @Test
    void leavesTheDocumentItWasGiven() {
        Map<String, Object> original = SampleConfig.document();

        List<Map<String, Object>> changed = List.of(
                settings(0, "request-size", 1L).change().apply(original),
                addGuard("default", "tool-names", "monitor").change().apply(original),
                PolicyEdits.removeGuard("default", 0).change().apply(original));

        assertThat(changed).doesNotContain(original);
        assertThat(original).isEqualTo(SampleConfig.document());
    }
}
