package io.github.jamalakhras.tollgate.core.policy;

/**
 * A check a policy runs on a request before it goes to the provider.
 *
 * <p>A policy calls its guards in order and stops at the first one that denies the request. A guard wrapped in
 * {@link MonitoredGuard} only has its denial recorded. Guards are shared by every request, so an implementation must
 * not keep per-request state.
 */
public interface Guard {

    /** The name this guard goes by in a request's guard steps and in the audit trail, such as {@code request-size}. */
    String type();

    /** Decides whether the request may go on. */
    Decision check(GuardRequest request);
}
