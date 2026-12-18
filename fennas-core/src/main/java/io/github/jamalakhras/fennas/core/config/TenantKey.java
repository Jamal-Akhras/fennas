package io.github.jamalakhras.fennas.core.config;

import java.util.HexFormat;
import java.util.Objects;

public record TenantKey(String id, String tenant, String sha256, Scope scope) {

    public enum Scope {
        INFERENCE("inference"),
        RECEIPTS("receipts");

        private final String configName;

        Scope(String configName) {
            this.configName = configName;
        }

        public String configName() {
            return configName;
        }

        public static Scope fromConfigName(String name) {
            return switch (name) {
                case "inference" -> INFERENCE;
                case "receipts" -> RECEIPTS;
                default -> throw new IllegalArgumentException("scope must be 'inference' or 'receipts'");
            };
        }
    }

    public TenantKey(String id, String tenant, String sha256) {
        this(id, tenant, sha256, Scope.INFERENCE);
    }

    public TenantKey {
        Objects.requireNonNull(scope, "scope");
        if (!id.matches("[0-9A-Za-z]{12}")) {
            throw new IllegalArgumentException("id must be the 12-character key ID printed by 'fennas keys create'");
        }
        if (!sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("sha256 must be 64 lowercase hex characters");
        }
    }

    public byte[] digest() {
        return HexFormat.of().parseHex(sha256);
    }
}
