package edu.team.harbor.store.order.model;

public enum OperationState {
    INTENT, IN_FLIGHT, PENDING, UNKNOWN, SUCCEEDED, DECLINED, CANCELLED, MANUAL_REVIEW
}
