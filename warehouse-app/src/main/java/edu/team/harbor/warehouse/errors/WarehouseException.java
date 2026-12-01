package edu.team.harbor.warehouse.errors;

import org.springframework.http.HttpStatus;

public class WarehouseException extends RuntimeException {
    private final String errorCode;
    private final HttpStatus status;

    public WarehouseException(String errorCode, String message, HttpStatus status) {
        super(message);
        this.errorCode = errorCode;
        this.status = status;
    }

    public String getErrorCode() { return errorCode; }
    public HttpStatus getStatus() { return status; }
}
