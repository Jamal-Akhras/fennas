package io.github.jamalakhras.fennas.server.admin;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.jamalakhras.fennas.gateway.Gateway;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;
import tools.jackson.databind.json.JsonMapper;

@RestController
@Tag(name = "Instance")
@RequestMapping(path = "/admin/v1/operations", produces = MediaType.APPLICATION_JSON_VALUE)
class OperationsController {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final Gateway gateway;
    private final ConfigurableApplicationContext application;
    private final AtomicBoolean stopping = new AtomicBoolean();

    OperationsController(Gateway gateway, ConfigurableApplicationContext application) {
        this.gateway = gateway;
        this.application = application;
    }

    @GetMapping("/readiness")
    @Operation(summary = "Check whether the gateway is accepting inference and the configured audit trail is writable")
    @ApiResponse(responseCode = "200", description = "Ready")
    @ApiResponse(
            responseCode = "503",
            description = "Draining or audit is unavailable",
            content = @Content(schema = @Schema(implementation = Readiness.class)))
    ResponseEntity<Readiness> readiness() {
        boolean healthy = gateway.auditHealthy();
        boolean draining = gateway.draining();
        boolean ready = healthy && !draining;
        @Nullable String code = draining ? "draining" : healthy ? null : "audit_unavailable";
        Readiness view =
                new Readiness(1, ready, draining, gateway.auditDirectory().isPresent(), healthy, code);
        return ResponseEntity.status(ready ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
                .cacheControl(CacheControl.noStore())
                .body(view);
    }

    @PostMapping("/stop")
    @Operation(
            summary = "Drain in-flight inference and gracefully stop this instance",
            description = "Rejects new inference calls while draining, but leaves receipt reads available. On timeout,"
                    + " keeps the process running in drain mode; retry the stop later. On success, acknowledges with"
                    + " 202 and closes the application so the last audit batch can seal.")
    @ApiResponse(
            responseCode = "202",
            description = "Drained, application shutdown has been scheduled",
            content = @Content(schema = @Schema(implementation = Stop.class)))
    @ApiResponse(
            responseCode = "503",
            description = "Drain did not complete; no shutdown was scheduled",
            content = @Content(schema = @Schema(implementation = Stop.class)))
    void stop(@RequestParam(name = "timeoutSeconds", defaultValue = "60") String timeout, HttpServletResponse response)
            throws IOException {
        Duration limit = timeout(timeout);
        AvailabilityChangeEvent.publish(application, ReadinessState.REFUSING_TRAFFIC);
        if (!gateway.drain(limit)) {
            write(response, HttpStatus.SERVICE_UNAVAILABLE, new Stop(1, false, "draining", "drain_incomplete"));
            return;
        }
        try {
            write(response, HttpStatus.ACCEPTED, new Stop(1, true, "stopping", null));
        } finally {
            if (stopping.compareAndSet(false, true)) {
                Thread.ofPlatform().name("fennas-graceful-stop").daemon(false).start(application::close);
            }
        }
    }

    private static Duration timeout(String value) {
        int seconds;
        try {
            seconds = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw AdminException.badQuery("timeoutSeconds must be an integer from 1 to 300");
        }
        if (seconds < 1 || seconds > 300) {
            throw AdminException.badQuery("timeoutSeconds must be an integer from 1 to 300");
        }
        return Duration.ofSeconds(seconds);
    }

    private static void write(HttpServletResponse response, HttpStatus status, Stop body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        response.setStatus(status.value());
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
        response.flushBuffer();
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Readiness(
            @JsonProperty("schema_version") int schemaVersion,
            boolean ready,
            boolean draining,
            @JsonProperty("receipts_enabled") boolean receiptsEnabled,
            @JsonProperty("audit_healthy") boolean auditHealthy,
            @Nullable String code) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    record Stop(
            @JsonProperty("schema_version") int schemaVersion,
            boolean drained,
            String state,
            @Nullable String code) {}
}
