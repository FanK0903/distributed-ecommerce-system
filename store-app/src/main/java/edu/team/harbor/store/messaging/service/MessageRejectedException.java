package edu.team.harbor.store.messaging.service;

public class MessageRejectedException extends RuntimeException {
    private final String reasonCode;
    private final boolean permanent;
    public MessageRejectedException(String reasonCode, boolean permanent) {
        super("Message processing could not complete."); this.reasonCode = reasonCode; this.permanent = permanent;
    }
    public String getReasonCode() { return reasonCode; }
    public boolean isPermanent() { return permanent; }
}
