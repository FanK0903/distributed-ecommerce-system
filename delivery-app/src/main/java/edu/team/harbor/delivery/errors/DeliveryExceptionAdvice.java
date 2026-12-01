package edu.team.harbor.delivery.errors;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.dao.DataIntegrityViolationException;
import java.time.Instant;
import java.util.Map;

@RestControllerAdvice
public class DeliveryExceptionAdvice {
    @ExceptionHandler(DeliveryException.class)
    public ResponseEntity<?> business(DeliveryException exception) {
        String code = exception.getMessage();
        return error(code.equals("NOT_FOUND") ? 404 : code.equals("SIMULATION_CONTROL_DISABLED") ? 403 : 409, code);
    }

    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<?> invalid(Exception exception) { return error(400, "INVALID_REQUEST"); }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<?> conflict(Exception exception) { return error(409, "IDENTITY_CONFLICT"); }

    private ResponseEntity<?> error(int status, String code) {
        return ResponseEntity.status(status).body(Map.of("code", code, "timestamp", Instant.now()));
    }
}
