package io.github.jamalakhras.tollgate.core.policy;

import java.util.Objects;

/**
 * Wraps a guard so that its denial is recorded in the request's guard steps and the audit trail but does not stop the
 * request. This is what {@code mode: monitor} in the config builds.
 */
public record MonitoredGuard(Guard guard) implements Guard {

    public MonitoredGuard {
        Objects.requireNonNull(guard, "guard");
    }

    public static Guard underlying(Guard guard) {
        return guard instanceof MonitoredGuard monitored ? monitored.guard() : guard;
    }

    @Override
    public String type() {
        return guard.type();
    }

    @Override
    public Decision check(GuardRequest request) {
        return guard.check(request);
    }
}
