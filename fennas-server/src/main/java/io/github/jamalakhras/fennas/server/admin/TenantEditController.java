package io.github.jamalakhras.fennas.server.admin;

import io.github.jamalakhras.fennas.server.admin.AdminResponses.EditFailures;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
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
class TenantEditController extends EditRoutes {

    private static final String NEEDS = " Needs If-Match with the config version, and FENNAS_ADMIN_EDITS=file to write."
            + " Asking for what the config already says writes nothing.";

    TenantEditController(ConfigEditor editor) {
        super(editor);
    }

    @PostMapping("/tenants")
    @Operation(
            summary = "Add a tenant",
            description = "Adds a tenant after the existing ones, with the models and, when given, the data class"
                    + " and policy. It has no key until one is created, and no budget or limits until they are set."
                    + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange add(
            @RequestBody TenantAdd body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(
                caller, ifMatch, TenantEdits.add(body.name(), body.models(), body.dataClass(), body.policy()), dryRun);
    }

    @DeleteMapping("/tenants/{tenant}")
    @Operation(
            summary = "Remove a tenant",
            description = "Removes the tenant with its budget and limits. Its past calls stay in the audit trail."
                    + " A tenant that still has keys is not removed: revoke them first." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange remove(
            @PathVariable String tenant,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, TenantEdits.remove(tenant), dryRun);
    }

    @PutMapping("/tenants/{tenant}/models")
    @Operation(
            summary = "Choose a tenant's models",
            description = "Sets the list of models the tenant may call. An empty list is kept, so the tenant still"
                    + " says it has none." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange models(
            @PathVariable String tenant,
            @RequestBody ModelsChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, TenantEdits.models(tenant, body.models()), dryRun);
    }

    @PutMapping("/tenants/{tenant}/policy")
    @Operation(
            summary = "Choose a tenant's policy",
            description = "Sets the policy that checks the tenant's calls." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange policy(
            @PathVariable String tenant,
            @RequestBody PolicyChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, TenantEdits.policy(tenant, body.policy()), dryRun);
    }

    @PutMapping("/tenants/{tenant}/data-class")
    @Operation(
            summary = "Set a tenant's data class",
            description = "Sets the data class the tenant's calls are treated as. null removes it." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange dataClass(
            @PathVariable String tenant,
            @RequestBody DataClassChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, TenantEdits.dataClass(tenant, body.dataClass()), dryRun);
    }

    @PutMapping("/tenants/{tenant}/limits")
    @Operation(
            summary = "Set a tenant's rate limits",
            description = "Sets the limits that are not null and removes the others. All three null removes the"
                    + " limits." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange limits(
            @PathVariable String tenant,
            @RequestBody LimitsChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(
                caller,
                ifMatch,
                TenantEdits.limits(tenant, body.requestsPerMinute(), body.tokensPerMinute(), body.concurrent()),
                dryRun);
    }

    @DeleteMapping("/tenants/{tenant}/budget")
    @Operation(
            summary = "Remove a tenant's budget",
            description = "Removes the tenant's budget, so nothing caps what it spends. What it has spent stays in"
                    + " the audit trail." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange removeBudget(
            @PathVariable String tenant,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, TenantEdits.removeBudget(tenant), dryRun);
    }

    @PutMapping("/tenants/{tenant}/show-costs")
    @Operation(
            summary = "Show a tenant what its calls cost",
            description = "When true, each answer to the tenant carries what the call cost, and the tenant may ask"
                    + " for dry runs. false removes the setting." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange showCosts(
            @PathVariable String tenant,
            @RequestBody ShowCostsChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, TenantEdits.showCosts(tenant, body.showCosts()), dryRun);
    }

    @PutMapping("/tenants/{tenant}/user-header")
    @Operation(
            summary = "Name the header that says which user is calling",
            description = "Sets the request header whose value is recorded, as a keyed hash, with each call of the"
                    + " tenant. null removes it. The audit trail must be on." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such tenant",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange userHeader(
            @PathVariable String tenant,
            @RequestBody UserHeaderChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, TenantEdits.userHeader(tenant, body.userHeader()), dryRun);
    }

    record TenantAdd(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The new tenant's name") @Nullable
            String name,

            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Names of models, at most 200") @Nullable
            List<@Nullable String> models,

            @Schema(requiredMode = RequiredMode.NOT_REQUIRED, description = "null leaves it out") @Nullable
            String dataClass,

            @Schema(requiredMode = RequiredMode.NOT_REQUIRED, description = "null leaves it out") @Nullable
            String policy) {}

    record ModelsChange(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Names of models, at most 200") @Nullable
            List<@Nullable String> models) {}

    record PolicyChange(
            @Schema(requiredMode = RequiredMode.REQUIRED) @Nullable
            String policy) {}

    record DataClassChange(
            @Schema(requiredMode = RequiredMode.NOT_REQUIRED, description = "null removes the data class") @Nullable
            String dataClass) {}

    record LimitsChange(
            @Schema(requiredMode = RequiredMode.NOT_REQUIRED, description = "A whole number above 0, or null") @Nullable
            Long requestsPerMinute,

            @Schema(requiredMode = RequiredMode.NOT_REQUIRED, description = "A whole number above 0, or null") @Nullable
            Long tokensPerMinute,

            @Schema(requiredMode = RequiredMode.NOT_REQUIRED, description = "A whole number above 0, or null") @Nullable
            Long concurrent) {}

    record ShowCostsChange(
            @Schema(requiredMode = RequiredMode.REQUIRED) @Nullable
            Boolean showCosts) {}

    record UserHeaderChange(
            @Schema(
                    requiredMode = RequiredMode.NOT_REQUIRED,
                    description = "A header name such as X-OpenWebUI-User-Id, or null to remove it")
            @Nullable
            String userHeader) {}
}
