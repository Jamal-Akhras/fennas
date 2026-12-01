package io.github.jamalakhras.fennas.core.audit;

public sealed interface AuditEntry permits AuditRecord, Seal {}
