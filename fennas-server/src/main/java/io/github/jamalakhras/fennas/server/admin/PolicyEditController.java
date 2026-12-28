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
import java.util.Map;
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
class PolicyEditController extends EditRoutes {

    private static final String NEEDS = " Needs If-Match with the config version, and FENNAS_ADMIN_EDITS=file to write."
            + " Asking for what the config already says writes nothing.";

    PolicyEditController(ConfigEditor editor) {
        super(editor);
    }

    @PostMapping("/policies/{policy}/guards")
    @Operation(
            summary = "Add a guard to a policy",
            description = "Adds a guard after the policy's others, with the settings its type takes. mode monitor"
                    + " makes it record what it would refuse and refuse nothing; leave mode out to enforce." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such policy",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange addGuard(
            @PathVariable String policy,
            @RequestBody GuardSettings body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(
                caller,
                ifMatch,
                PolicyEdits.addGuard(
                        policy, body.type(), body.mode(), body.maxBytes(), body.regions(), body.allow(), body.refuse()),
                dryRun);
    }

    @PutMapping("/policies/{policy}/guards/{index}")
    @Operation(
            summary = "Change a guard's settings",
            description = "Replaces the settings of the guard at this position under guards, from 0. Its type and its"
                    + " mode stay as they are: the type in the body must be the guard's own, and mode must be left"
                    + " out. The mode is changed with PUT /admin/v1/policies/{policy}/guards/{index}/mode." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid, or its type is not the guard's",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such policy or guard",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange guardSettings(
            @PathVariable String policy,
            @PathVariable int index,
            @RequestBody GuardSettings body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(
                caller,
                ifMatch,
                PolicyEdits.guardSettings(
                        policy,
                        index,
                        body.type(),
                        body.mode(),
                        body.maxBytes(),
                        body.regions(),
                        body.allow(),
                        body.refuse()),
                dryRun);
    }

    @DeleteMapping("/policies/{policy}/guards/{index}")
    @Operation(
            summary = "Remove a guard from a policy",
            description = "Removes the guard at this position under guards, from 0. The guards after it move up one."
                    + " The reader refuses a policy that loses the data-class guard while a tenant has a data class."
                    + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "404",
            description = "No such policy or guard",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange removeGuard(
            @PathVariable String policy,
            @PathVariable int index,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, PolicyEdits.removeGuard(policy, index), dryRun);
    }

    @PutMapping("/policies/{policy}/features/{feature}")
    @Operation(
            summary = "Allow a feature for data classes",
            description = "Sets the data classes a policy lets use the feature. An empty list removes the feature, so"
                    + " every class is refused it. The reader refuses a list that a stricter class could gain a"
                    + " feature through." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid, or the feature name is unknown",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such policy",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange feature(
            @PathVariable String policy,
            @Parameter(
                            description = "The feature",
                            schema =
                                    @Schema(
                                            allowableValues = {
                                                "remote-images",
                                                "remote-documents",
                                                "provider-files",
                                                "web-search",
                                                "unreviewed-fields",
                                                "unread-attachments",
                                                "cover-images"
                                            }))
                    @PathVariable
                    String feature,
            @RequestBody DataClassesChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, PolicyEdits.feature(policy, feature, body.dataClasses()), dryRun);
    }

    @PutMapping("/policies/{policy}/redact/{detector}")
    @Operation(
            summary = "Redact what a detector finds",
            description = "Sets the data classes whose requests have what the detector finds replaced by a"
                    + " placeholder. An empty list stops redacting it. The detector is a built-in one or one defined"
                    + " under detectors. The reader refuses a list that a stricter class could escape, and a class"
                    + " both redacted and refused." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such policy",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange redact(
            @PathVariable String policy,
            @PathVariable String detector,
            @RequestBody DataClassesChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, PolicyEdits.redact(policy, detector, body.dataClasses()), dryRun);
    }

    @PutMapping("/policies/{policy}/refuse/{detector}")
    @Operation(
            summary = "Refuse what a detector finds",
            description = "Sets the data classes whose requests are refused when the detector finds something. An"
                    + " empty list stops refusing it. The detector is a built-in one or one defined under detectors."
                    + " The reader refuses a list that a stricter class could escape, and a class both redacted and"
                    + " refused." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No such policy",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange refuse(
            @PathVariable String policy,
            @PathVariable String detector,
            @RequestBody DataClassesChange body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, PolicyEdits.refuse(policy, detector, body.dataClasses()), dryRun);
    }

    @PostMapping("/policies")
    @Operation(
            summary = "Add a policy",
            description = "Adds a policy after the existing ones: empty, which checks nothing, or a copy of the policy"
                    + " named in from, with its guards, features, redactions and refusals." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "400",
            description = "The body is not valid",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @ApiResponse(
            responseCode = "404",
            description = "No policy named in from",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange add(
            @RequestBody PolicyAdd body,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, PolicyEdits.add(body.name(), body.from()), dryRun);
    }

    @DeleteMapping("/policies/{policy}")
    @Operation(
            summary = "Remove a policy",
            description = "Removes the policy. A policy that tenants use is not removed: give them another policy"
                    + " first. The policy named default is used by every tenant with no policy of its own." + NEEDS)
    @ApiResponse(responseCode = "200", description = "The version now running, and whether the file changed")
    @ApiResponse(
            responseCode = "404",
            description = "No such policy",
            content = @Content(schema = @Schema(implementation = AdminError.class)))
    @EditFailures
    ConfigChange remove(
            @PathVariable String policy,
            @Parameter(description = DRY_RUN) @RequestParam(defaultValue = "false") boolean dryRun,
            @RequestHeader(value = "If-Match", required = false) @Nullable String ifMatch,
            @RequestAttribute(AdminCaller.ATTRIBUTE) AdminCaller caller) {
        return change(caller, ifMatch, PolicyEdits.remove(policy), dryRun);
    }

    record PolicyAdd(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "The new policy's name") @Nullable
            String name,

            @Schema(
                    requiredMode = RequiredMode.NOT_REQUIRED,
                    description = "A policy to copy, or null for an empty one")
            @Nullable
            String from) {}

    record DataClassesChange(
            @Schema(requiredMode = RequiredMode.REQUIRED, description = "Names of data classes, at most 200") @Nullable
            List<@Nullable String> dataClasses) {}

    record GuardSettings(
            @Schema(
                    requiredMode = RequiredMode.REQUIRED,
                    allowableValues = {"request-size", "data-class", "tool-names"})
            @Nullable
            String type,

            @Schema(
                    requiredMode = RequiredMode.NOT_REQUIRED,
                    description = "When adding, monitor or enforce (the default). Must be left out when changing",
                    allowableValues = {"enforce", "monitor"})
            @Nullable
            String mode,

            @Schema(requiredMode = RequiredMode.NOT_REQUIRED, description = "For request-size: a whole number above 0")
            @Nullable
            Long maxBytes,

            @Schema(
                    requiredMode = RequiredMode.NOT_REQUIRED,
                    description = "For data-class: each data class and the regions its calls may go to")
            @Nullable
            Map<String, @Nullable List<@Nullable String>> regions,

            @Schema(
                    requiredMode = RequiredMode.NOT_REQUIRED,
                    description = "For tool-names: the only tools allowed, at most 200")
            @Nullable
            List<@Nullable String> allow,

            @Schema(
                    requiredMode = RequiredMode.NOT_REQUIRED,
                    description = "For tool-names: the tools refused, at most 200")
            @Nullable
            List<@Nullable String> refuse) {}
}
