package edu.team.harbor.store.order.integration;

public class RemoteCallException extends RuntimeException {
    public enum Kind { UNKNOWN, NOT_FOUND, PRODUCT_NOT_STOCKED, CONFIGURATION, PROTOCOL }
    private final Kind kind;
    private final String reasonCode;
    public RemoteCallException(Kind kind, String reasonCode) {
        super("External request did not produce a confirmed result.");
        this.kind = kind; this.reasonCode = reasonCode;
    }
    public Kind getKind() { return kind; }
    public String getReasonCode() { return reasonCode; }
}
