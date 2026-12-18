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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> document, String policy, String section) {
        return (Map<String, Object>)
                Objects.requireNonNull(policy(document, policy).get(section));
    }

    @Test
    void setsAListOfDataClassesForAFeatureARedactionAndARefusal() {
        ConfigOperation feature = PolicyEdits.feature("default", "remote-images", List.of("internal", "confidential"));
        ConfigOperation redact = PolicyEdits.redact("default", "phone", List.of("internal", "confidential"));
        ConfigOperation refuse = PolicyEdits.refuse("default", "card", List.of("confidential", "internal", "public"));

        assertThat(section(apply(feature), "default", "features"))
                .containsEntry("remote-images", List.of("internal", "confidential"));
        assertThat(keysOf(section(apply(redact), "default", "redact"))).containsExactly("email", "phone");
        assertThat(keysOf(section(apply(refuse), "default", "refuse"))).containsExactly("secret", "card");
        assertThat(feature.name()).isEqualTo("policy-feature");
        assertThat(feature.path()).isEqualTo("policies.default.features.remote-images");
        assertThat(redact.name()).isEqualTo("policy-redact");
        assertThat(redact.path()).isEqualTo("policies.default.redact.phone");
        assertThat(refuse.name()).isEqualTo("policy-refuse");
        assertThat(refuse.path()).isEqualTo("policies.default.refuse.card");
    }

    @Test
    void createsTheSectionWhenThePolicyHadNone() {
        Map<String, Object> changed = apply(PolicyEdits.redact("loose", "email", List.of("public")));

        assertThat(keysOf(policy(changed, "loose"))).containsExactly("guards", "redact");
        assertThat(section(changed, "loose", "redact")).containsEntry("email", List.of("public"));
    }

    @Test
    void anEmptyListRemovesTheEntryAndTheLastEntryRemovesTheSection() {
        Map<String, Object> more = PolicyEdits.redact("default", "phone", List.of("confidential"))
                .change()
                .apply(SampleConfig.document());

        Map<String, Object> one =
                PolicyEdits.redact("default", "email", List.of()).change().apply(more);
        Map<String, Object> none = apply(PolicyEdits.redact("default", "email", List.of()));

        assertThat(keysOf(section(one, "default", "redact"))).containsExactly("phone");
        assertThat(policy(none, "default")).doesNotContainKey("redact");
        assertThat(policy(apply(PolicyEdits.refuse("default", "secret", List.of())), "default"))
                .doesNotContainKey("refuse");
        assertThat(policy(apply(PolicyEdits.feature("default", "remote-images", List.of())), "default"))
                .doesNotContainKey("features");
    }

    @Test
    void refusesAnUnknownFeatureAndAListThatIsNotAList() {
        assertThatThrownBy(() -> PolicyEdits.feature("default", "nope", List.of()))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("feature must be one of remote-images, remote-documents, provider-files, web-search,"
                        + " unreviewed-fields, unread-attachments, cover-images, was nope");
        assertThatThrownBy(() -> PolicyEdits.redact("default", "email", null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("dataClasses must be a list of at most 200 items");
    }

    @Test
    void doesNotFindAMissingPolicyForAFeatureOrADetector() {
        List<ConfigOperation> operations = List.of(
                PolicyEdits.feature("nobody", "web-search", List.of()),
                PolicyEdits.redact("nobody", "email", List.of()),
                PolicyEdits.refuse("nobody", "email", List.of()));

        for (ConfigOperation operation : operations) {
            assertThatThrownBy(() -> apply(operation))
                    .as(operation.name())
                    .isInstanceOf(ConfigEdits.NotFound.class)
                    .hasMessage("No policy named 'nobody'");
        }
    }

    @Test
    void refusesARedactionAStricterClassCouldAvoid() {
        assertThatThrownBy(() -> read(PolicyEdits.redact("default", "email", List.of("internal"))))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("lists internal but not confidential, so tenants.app could avoid it by asking"
                        + " for confidential");
    }

    @Test
    void acceptsDroppingARedactionEverywhere() {
        assertThat(policyOf(read(PolicyEdits.redact("default", "email", List.of())), "default")
                        .redacts("internal"))
                .isEmpty();
    }

    @Test
    void refusesAFeatureAStricterClassCouldGain() {
        assertThatThrownBy(() -> read(PolicyEdits.feature("default", "remote-images", List.of("confidential"))))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("lists confidential but not internal, so tenants.app could gain it by asking"
                        + " for confidential");
    }

    @Test
    void refusesToRefuseWhatIsRedactedForTheSameClass() {
        assertThatThrownBy(() -> read(PolicyEdits.refuse("default", "email", List.of("internal"))))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("is both redacted and refused");
    }

    @Test
    void refusesADetectorThatIsNotDefined() {
        assertThatThrownBy(() -> read(PolicyEdits.redact("default", "nothing-like-this", List.of("internal"))))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("names no detector")
                .hasMessageContaining("secret, email, card, iban, national-id, phone, ip");
    }

    @Test
    void refusesWebSearchForAClassWhoseModelHasNoSearchPrice() {
        assertThatThrownBy(() -> read(PolicyEdits.feature("loose", "web-search", List.of("public"))))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("tenants.research may use web search, so models.sonnet needs price.webSearch"
                        + " and maxWebSearches");
    }

    @Test
    void addsAnEmptyPolicyAfterTheOthers() {
        ConfigOperation operation = PolicyEdits.add("strict", null);

        Map<String, Object> changed = apply(operation);

        assertThat(keysOf(ConfigEdits.mapOf(changed.get("policies")))).containsExactly("default", "loose", "strict");
        assertThat(policy(changed, "strict")).isEmpty();
        assertThat(operation.name()).isEqualTo("policy-add");
        assertThat(operation.path()).isEqualTo("policies.strict");
        assertThat(read(operation).policies()).containsKey("strict");
    }

    @Test
    void copiesEveryKeyOfThePolicyItIsFrom() {
        Map<String, Object> changed = apply(PolicyEdits.add("strict", "default"));

        assertThat(policy(changed, "strict")).isEqualTo(policy(changed, "default"));
        assertThat(keysOf(policy(changed, "strict"))).containsExactly("guards", "features", "redact", "refuse");
    }

    @Test
    void laterChangesToACopyDoNotShowInTheSource() {
        Map<String, Object> changed = apply(PolicyEdits.add("strict", "default"));

        Map<String, Object> edited = PolicyEdits.guardSettings("strict", 0, "request-size", null, 5L, null, null, null)
                .change()
                .apply(changed);
        guards(changed, "strict").getFirst().put("maxBytes", 1L);
        section(changed, "strict", "redact").put("phone", List.of("internal"));

        assertThat(guards(edited, "default").getFirst()).containsEntry("maxBytes", 1048576);
        assertThat(guards(changed, "default").getFirst()).containsEntry("maxBytes", 1048576);
        assertThat(section(changed, "default", "redact")).doesNotContainKey("phone");
    }

    @Test
    void doesNotAddAPolicyWhoseNameIsTaken() {
        assertThatThrownBy(() -> apply(PolicyEdits.add("loose", null)))
                .isInstanceOfSatisfying(
                        ConfigEdits.Conflict.class, e -> assertThat(e.code()).isEqualTo("already_exists"))
                .hasMessage("A policy named 'loose' already exists");
    }

    @Test
    void doesNotCopyAPolicyThatIsNotThere() {
        assertThatThrownBy(() -> apply(PolicyEdits.add("strict", "nope")))
                .isInstanceOf(ConfigEdits.NotFound.class)
                .hasMessage("No policy named 'nope'");
    }

    @Test
    void refusesABlankNameAndABlankSource() {
        assertThatThrownBy(() -> PolicyEdits.add(" ", null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("name is required");
        assertThatThrownBy(() -> PolicyEdits.add("x".repeat(201), null))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("name must be at most 200 characters");
        assertThatThrownBy(() -> PolicyEdits.add("strict", ""))
                .isInstanceOf(ConfigEdits.BadEdit.class)
                .hasMessage("from is required");
    }

    @Test
    void leavesTheRulesOfAPolicyNameToTheReader() {
        assertThatThrownBy(() -> read(PolicyEdits.add("two words", null)))
                .isInstanceOf(InvalidConfigException.class)
                .hasMessageContaining("letters, digits");
    }

    @Test
    void doesNotRemoveAPolicyThatTenantsUse() {
        assertThatThrownBy(() -> apply(PolicyEdits.remove("loose")))
                .isInstanceOfSatisfying(
                        ConfigEdits.Conflict.class, e -> assertThat(e.code()).isEqualTo("in_use"))
                .hasMessage("Policy 'loose' is used by tenants open, research. Give them another policy first");
    }

    @Test
    void countsTheTenantsWithNoPolicyLineAsUsingDefault() {
        assertThatThrownBy(() -> apply(PolicyEdits.remove("default")))
                .isInstanceOfSatisfying(
                        ConfigEdits.Conflict.class, e -> assertThat(e.code()).isEqualTo("in_use"))
                .hasMessage("Policy 'default' is used by tenants app, paid. Give them another policy first");
    }

    @Test
    void removesAPolicyNoTenantUses() {
        Map<String, Object> added = apply(PolicyEdits.add("strict", "default"));
        ConfigOperation operation = PolicyEdits.remove("strict");

        Map<String, Object> changed = operation.change().apply(added);

        assertThat(keysOf(ConfigEdits.mapOf(changed.get("policies")))).containsExactly("default", "loose");
        assertThat(operation.name()).isEqualTo("policy-remove");
        assertThat(operation.path()).isEqualTo("policies.strict");
    }

    @Test
    void doesNotFindAPolicyToRemove() {
        assertThatThrownBy(() -> apply(PolicyEdits.remove("nobody")))
                .isInstanceOf(ConfigEdits.NotFound.class)
                .hasMessage("No policy named 'nobody'");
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
