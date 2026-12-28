package io.github.jamalakhras.fennas.server.cli;

import io.github.jamalakhras.fennas.core.audit.AuditKeys;
import io.github.jamalakhras.fennas.core.auth.ApiKey;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;

final class Init {

    static final String CONFIG = "fennas.yaml";
    static final String SECRETS = "fennas.env";
    static final String TENANT_KEY = "fennas-tenant.key";
    static final String TENANT = "my-app";

    private static final int ADMIN_TOKEN_BYTES = 32;

    private Init() {}

    static Created create(Path directory, SecureRandom random) throws IOException {
        return create(directory, random, false);
    }

    static Created create(Path directory, SecureRandom random, boolean saveTenantKey) throws IOException {
        Path config = directory.resolve(CONFIG);
        Path secrets = directory.resolve(SECRETS);
        Path tenantKey = directory.resolve(TENANT_KEY);
        for (Path file : saveTenantKey ? List.of(config, secrets, tenantKey) : List.of(config, secrets)) {
            if (Files.exists(file)) {
                throw new FileAlreadyExistsException(file.toString());
            }
        }
        Files.createDirectories(directory);
        AuditKeys.NewKeys auditKeys = AuditKeys.generate(random);
        ApiKey key = ApiKey.generate(random);
        byte[] adminToken = new byte[ADMIN_TOKEN_BYTES];
        random.nextBytes(adminToken);
        writePrivately(secrets, """
                FENNAS_AUDIT_SIGNING_KEY=%s
                FENNAS_AUDIT_HMAC_KEY=%s
                FENNAS_ADMIN_TOKEN=%s
                FENNAS_ADMIN_EDITS=file
                """.formatted(
                auditKeys.signingKey(), auditKeys.hmacKey(), HexFormat.of().formatHex(adminToken)));
        if (saveTenantKey) {
            writePrivately(tenantKey, key.value() + "\n");
        }
        Files.writeString(
                config,
                """
                dataClasses: [public, internal, confidential]

                providers:
                  ollama: { format: openai, baseUrl: "http://localhost:11434/v1", region: local }

                models:
                  qwen3:
                    provider: ollama
                    upstream: "qwen3:8b"
                    price: free
                    maxOutputTokens: { default: 1024, cap: 4096 }

                tenants:
                  %1$s:
                    models: [qwen3]
                    dataClass: internal
                    userHeader: X-Fennas-User

                keys:
                  - { id: %2$s, tenant: %1$s, sha256: %3$s }

                policies:
                  default:
                    guards:
                      - { type: request-size, maxBytes: 1048576 }
                      - type: data-class
                        regions: { public: [local], internal: [local], confidential: [local] }
                    features:
                      remote-images: [public, internal]
                    redact:
                      card: [public, internal, confidential]
                    refuse:
                      secret: [public, internal, confidential]

                audit:
                  mode: sync
                  directory: audit
                  publicKey: %4$s
                  signingKey: ${env:FENNAS_AUDIT_SIGNING_KEY}
                  hmacKey: ${env:FENNAS_AUDIT_HMAC_KEY}
                """.formatted(TENANT, key.id(), key.sha256(), auditKeys.publicKey()),
                StandardOpenOption.CREATE_NEW);
        return new Created(config, secrets, key);
    }

    static void writePrivately(Path file, String content) throws IOException {
        var attributes = file.getFileSystem().supportedFileAttributeViews();
        if (attributes.contains("posix")) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else if (attributes.contains("acl")) {
            Files.createFile(file);
            AclFileAttributeView acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
            if (acl == null) {
                throw new IOException("Could not restrict credential file permissions");
            }
            var owner = acl.getOwner();
            acl.setAcl(List.of(AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                    .build()));
            if (acl.getAcl().stream()
                    .anyMatch(entry -> entry.type() == AclEntryType.ALLOW
                            && !entry.principal().equals(owner))) {
                throw new IOException("The filesystem did not restrict the credential file to its owner");
            }
        } else {
            throw new IOException("This filesystem does not support private credential files");
        }
        Files.writeString(file, content, StandardOpenOption.TRUNCATE_EXISTING);
    }

    record Created(Path config, Path secrets, ApiKey key) {}
}
