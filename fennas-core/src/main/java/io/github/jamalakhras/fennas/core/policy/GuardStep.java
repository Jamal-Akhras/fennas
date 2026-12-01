package io.github.jamalakhras.fennas.core.policy;

import java.time.Duration;

public record GuardStep(String guard, Decision decision, Duration duration, boolean monitored) {

    public GuardStep(String guard, Decision decision, Duration duration) {
        this(guard, decision, duration, false);
    }
}
