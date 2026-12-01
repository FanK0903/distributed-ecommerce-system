package edu.team.harbor.store.messaging.model;

public enum OutboxState {
    READY, IN_FLIGHT, PUBLISHED, MANUAL_REVIEW
}
