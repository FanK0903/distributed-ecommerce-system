package edu.team.harbor.warehouse.errors;

import java.time.Instant;

public record ApiError(String errorCode, String message, Instant timestamp) {
}
