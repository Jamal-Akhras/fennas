package io.github.jamalakhras.fennas.server.admin;

import io.github.jamalakhras.fennas.gateway.ConfigOperation;
import io.github.jamalakhras.fennas.gateway.EditRejected;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

abstract class EditRoutes {

    static final String DRY_RUN = "true to check the change and answer with its diff without writing anything";

    private final ConfigEditor editor;

    EditRoutes(ConfigEditor editor) {
        this.editor = editor;
    }

    ConfigChange change(AdminCaller caller, @Nullable String ifMatch, ConfigOperation operation, boolean dryRun) {
        return editor.apply(caller, ifMatch, List.of(operation), dryRun);
    }

    @ExceptionHandler
    ResponseEntity<AdminError> editsOff(ConfigEditor.EditsOff e) {
        return editsOff();
    }

    private static ResponseEntity<AdminError> editsOff() {
        return error(
                HttpStatus.CONFLICT,
                "edits_off",
                "Edits are off. Set FENNAS_ADMIN_EDITS=file to let the admin API rewrite fennas.yaml");
    }

    private ResponseEntity<AdminError> invalid(String message, HttpServletRequest request) {
        boolean dryRun = "true".equalsIgnoreCase(request.getParameter("dryRun"));
        return editor.on() || dryRun ? error(HttpStatus.BAD_REQUEST, "invalid_request", message) : editsOff();
    }

    @ExceptionHandler
    ResponseEntity<AdminError> noVersion(ConfigEditor.NoVersion e) {
        return error(
                HttpStatus.PRECONDITION_REQUIRED,
                "precondition_required",
                "Send If-Match with the config version from GET /admin/v1/config");
    }

    @ExceptionHandler
    ResponseEntity<AdminError> rejected(EditRejected e) {
        HttpStatus status = e.code().equals(EditRejected.CONFIG_CHANGED)
                ? HttpStatus.PRECONDITION_FAILED
                : HttpStatus.INTERNAL_SERVER_ERROR;
        return error(status, e.code(), String.valueOf(e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<AdminError> notFound(ConfigEdits.NotFound e) {
        return error(HttpStatus.NOT_FOUND, "not_found", String.valueOf(e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<AdminError> conflict(ConfigEdits.Conflict e) {
        return error(HttpStatus.CONFLICT, e.code(), String.valueOf(e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<AdminError> badEdit(ConfigEdits.BadEdit e, HttpServletRequest request) {
        return invalid(String.valueOf(e.getMessage()), request);
    }

    @ExceptionHandler
    ResponseEntity<AdminError> unreadable(HttpMessageNotReadableException e, HttpServletRequest request) {
        return invalid("The request body is not valid", request);
    }

    @ExceptionHandler
    ResponseEntity<AdminError> mismatch(MethodArgumentTypeMismatchException e, HttpServletRequest request) {
        if (e.getName().equals("dryRun")) {
            return error(HttpStatus.BAD_REQUEST, "invalid_request", "dryRun must be true or false");
        }
        return invalid(e.getName() + " must be a number", request);
    }

    private static ResponseEntity<AdminError> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(new AdminError(code, message));
    }
}
