package edu.team.harbor.delivery.errors;

public class DeliveryException extends RuntimeException {
    public DeliveryException(String code) { super(code); }
}
