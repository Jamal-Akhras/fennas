package io.github.jamalakhras.fennas.core.audit;

public sealed interface AuditRecord extends AuditEntry permits Intent, Outcome {

    String id();
}
