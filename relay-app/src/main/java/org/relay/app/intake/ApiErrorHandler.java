package org.relay.app.intake;

import java.io.IOException;
import java.util.List;
import org.relay.app.routing.RoutePlanningException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrorHandler {
    private static final Logger LOG = LoggerFactory.getLogger(ApiErrorHandler.class);

    private final org.relay.app.observability.RelayTelemetry telemetry;
    public ApiErrorHandler(org.relay.app.observability.RelayTelemetry telemetry) {this.telemetry=telemetry;}

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorBody> api(ApiException error) {
        return response(error.status(), error.code(), error.getMessage(), error.violations());
    }

    @ExceptionHandler(RoutePlanningException.class)
    ResponseEntity<ErrorBody> route(RoutePlanningException error) {
        return response(422, error.code(), error.getMessage(), error.violations().stream()
                .map(v -> new ApiException.Violation(v.path(), v.message())).toList());
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<ErrorBody> storage(RuntimeException error) {
        LOG.warn("Storage operation unavailable: {}", error.getClass().getSimpleName());
        return response(503, "STORAGE_UNAVAILABLE",
                "Storage is unavailable; acceptance may be uncertain. Retry an event with the same source and id, or a replay with the same requestId and parameters", List.of());
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ErrorBody> media(HttpMediaTypeNotSupportedException error) {
        return response(415, "UNSUPPORTED_MEDIA_TYPE", "Use the Content-Type documented for this endpoint", List.of());
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, org.springframework.web.bind.MissingServletRequestParameterException.class})
    ResponseEntity<ErrorBody> query(Exception error) {
        return response(400, "INVALID_QUERY", "Invalid request parameter", List.of());
    }

    @ExceptionHandler(IOException.class)
    ResponseEntity<ErrorBody> body(IOException error) {
        return response(400, "MALFORMED_JSON", "Could not read the request body", List.of());
    }

    private ResponseEntity<ErrorBody> response(int status, String code, String message,
                                                      List<ApiException.Violation> violations) {
        telemetry.count("relay.api.errors","status",String.valueOf(status),"category",
            "CAPACITY_EXCEEDED".equals(code)?"capacity":status==503?"storage":status==409?"conflict":"invalid_request");
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ErrorBody(code, message, violations));
    }

    public record ErrorBody(String code, String message, List<ApiException.Violation> violations) {}
}
