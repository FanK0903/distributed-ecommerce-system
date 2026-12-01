package edu.team.harbor.email.messaging.model;

public enum FailureState {
    RETRY_QUEUED, DEAD_LETTER, REPLAY_QUEUED, RECOVERED
}
