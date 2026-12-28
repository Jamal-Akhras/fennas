package io.github.jamalakhras.fennas.server.admin;

import io.github.jamalakhras.fennas.core.auth.ApiKey;
import io.github.jamalakhras.fennas.core.config.TenantKey;
import io.github.jamalakhras.fennas.server.admin.AdminResponses.EditFailures;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.security.SecureRandom;
import org.jspecify.annotations.Nullable;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Configuration", description = "The configuration this instance runs")
@RequestMapping(path = "/admin/v1", produces = MediaType.APPLICATION_JSON_VALUE)
class ConfigEditController extends EditRoutes {

    private final SecureRandom random = new SecureRandom();

    ConfigEditController(ConfigEditor editor) {
        super(editor);
    }

    @PutMapping("/policies/{policy}/guards/{index}/mode")
    @Operation(
            summary = "Switch a guard between enforce and monitor",
            description = "Rewrites fennas.yaml and swaps the new configuration in. The guard is named by its"
                    + " policy and its position under guards, from 0, as GET /admin/v1/config lists them. Needs"
                    + " If-Match with the config version, and FENNAS_ADMIN_EDITS=file. Asking for the mode the"
                    + " guard already has writes nothing.")
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body or the mode is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such policy or guard",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange guardMode(
            @PathVariable String policy,
            @PathVariable int index,
            @RequestBody GuardMode body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, ConfigEdits.guardMode(policy, index, body.mode()), dryRun);
    }

    @PutMapping("/tenants/{tenant}/budget")
    @Operation(
            summary = "Set a tenant's budget",
            description = "Rewrites fennas.yaml with the tenant's budget, in the config's currency, and swaps the"
                    + " new configuration in. It sets a budget on a tenant that had none and replaces one that"
                    + " existed. What is already spent stays counted when only the limit changes; changing the"
                    + " period counts the spend again from the audit trail. Needs If-Match with the config"
                    + " version, and"
                    + " FENNAS_ADMIN_EDITS=file.")
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body, the limit or the period is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange budget(
            @PathVariable String tenant,
            @RequestBody BudgetChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, ConfigEdits.budget(tenant, body.limit(), body.period()), dryRun);
    }

    @PostMapping("/tenants/{tenant}/keys")
    @Operation(
            summary = "Create a key for a tenant",
            description = "Makes a key as 'fennas keys create' does, writes its metadata and hash to"
                    + " fennas.yaml, and swaps the new configuration in. The key is in this response and nowhere"
                    + " else: it is not logged, not kept and cannot be asked for again. Needs If-Match with the"
                    + " config version, and FENNAS_ADMIN_EDITS=file.")
    @ApiResponse(responseCode = "201", description = "The new key, shown once")
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ResponseEntity<CreatedKey> createKey(
            @PathVariable String tenant,
            @Parameter(
                            description = "Issue an inference key or a read-only tenant receipt key",
                            schema =
                                    @Schema(
                                            defaultValue = "inference",
                                            allowableValues = {"inference", "receipts"}))
                    @RequestParam(name = "scope", required = false)
                    @Nullable
                    String scope,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        TenantKey.Scope keyScope;
        try {
            keyScope = scope == null ? TenantKey.Scope.INFERENCE : TenantKey.Scope.fromConfigName(scope);
        } catch (IllegalArgumentException e) {
            throw AdminException.badQuery("scope must be 'inference' or 'receipts'");
        }
        ApiKey key = ApiKey.generate(random);
        ConfigChange change =
                change(caller, ifMatch, ConfigEdits.addKey(tenant, key.id(), key.sha256(), keyScope), false);
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())
                .body(new CreatedKey(
                        key.value(), key.id(), tenant, change.version(), change.previous(), change.diff()));
    }

    @DeleteMapping("/keys/{id}")
    @Operation(
            summary = "Revoke a key",
            description = "Removes the key's entry from fennas.yaml and swaps the new configuration in. The key gets"
                    + " 401 from then on; calls already running finish. A tenant's last key may be revoked. Needs"
                    + " If-Match with the config version, and FENNAS_ADMIN_EDITS=file.")
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "404",
            description = "No key with that ID",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange revokeKey(
            @PathVariable String id,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, ConfigEdits.removeKey(id), dryRun);
    }

    record GuardMode(
            @Schema(
                    requiredMode = RequiredMode.REQUIRED,
                    allowableValues = {"enforce", "monitor"})
            String mode) {}

    record BudgetChange(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "A decimal, not negative", example = "50")
            String limit,

            @Schema(
                    requiredMode = RequiredMode.REQUIRED,
                    allowableValues = {"daily", "monthly", "total"})
            String period) {}

    record CreatedKey(
            @Schema(
                    requiredMode = RequiredMode.REQUIRED,
                    description = "The whole key. It is in this response and nowhere else",
                    example = "fen_EXAMPLEKEYID_0000000000000000000000000000000000000000000")
            String key,

            @Schema(requiredMode = RequiredMode.REQUIRED) String id,
            @Schema(requiredMode = RequiredMode.REQUIRED) String tenant,

            @Schema(requiredMode = RequiredMode.REQUIRED, description = "SHA-256 of the configuration now running")
            String version,

            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The version the edit was made against")
            String previous,

            @Schema(
                    requiredMode = RequiredMode.REQUIRED,
                    description = "A unified diff of fennas.yaml as Fennas writes it, before and after. Key hashes"
                            + " and detector patterns and terms are shown as (hidden)")
            String diff) {

        @Override
        public String toString() {
            return "CreatedKey[id=" + id + ", tenant=" + tenant + "]";
        }
    }
}
