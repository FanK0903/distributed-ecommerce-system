package edu.team.harbor.email.messaging.model;

public enum OutboxState {
    READY, IN_FLIGHT, PUBLISHED, MANUAL_REVIEW
}
