package edu.team.harbor.store.errors;

import org.springframework.http.HttpStatus;
import java.util.UUID;

public class StoreException extends RuntimeException {
    private final String errorCode;
    private final HttpStatus status;
    private final UUID operationId;
    private final boolean retryable;
    private final boolean outcomeKnown;

    public StoreException(String errorCode, String publicMessage, HttpStatus status,
            UUID operationId, boolean retryable, boolean outcomeKnown) {
        super(publicMessage);
        this.errorCode = errorCode;
        this.status = status;
        this.operationId = operationId;
        this.retryable = retryable;
        this.outcomeKnown = outcomeKnown;
    }

    public String getErrorCode() { return errorCode; }
    public HttpStatus getStatus() { return status; }
    public UUID getOperationId() { return operationId; }
    public boolean isRetryable() { return retryable; }
    public boolean isOutcomeKnown() { return outcomeKnown; }
}
