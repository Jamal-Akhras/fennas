package io.github.jamalakhras.tollgate.core.policy;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * What a request uses beyond plain text, as reviewed before the guards run.
 *
 * @param refused a message for each thing the request uses that Tollgate always refuses
 * @param unreviewed a message for each field or beta that Tollgate has not reviewed
 * @param used the optional features the request uses, which a policy must allow for the data class
 * @param tools the names of the tools the request defines
 */
public record RequestFeatures(List<String> refused, List<String> unreviewed, Set<Feature> used, List<String> tools) {

    public static final RequestFeatures NONE = new RequestFeatures(List.of(), List.of(), Set.of(), List.of());

    public RequestFeatures {
        refused = List.copyOf(refused);
        unreviewed = List.copyOf(unreviewed);
        tools = List.copyOf(tools);
        used = used.isEmpty() ? Set.of() : Collections.unmodifiableSet(EnumSet.copyOf(used));
    }
}
