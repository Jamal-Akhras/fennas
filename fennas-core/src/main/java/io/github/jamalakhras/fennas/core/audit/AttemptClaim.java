package io.github.jamalakhras.fennas.core.audit;

public record AttemptClaim(State state, Attempt attempt, AttemptEvidence evidence) {

    public enum State {
        NEW,
        REPLAY,
        CONFLICT
    }
}
