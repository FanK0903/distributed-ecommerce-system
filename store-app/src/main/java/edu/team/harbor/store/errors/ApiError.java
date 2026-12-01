package edu.team.harbor.store.errors;

import java.time.Instant;
import java.util.UUID;

public record ApiError(String errorCode, String message, String correlationId,
        UUID operationId, boolean retryable, boolean outcomeKnown, Instant timestamp) {
}
