package edu.team.harbor.store.messaging.model;

public enum FailureState {
    RETRY_QUEUED, DEAD_LETTER, REPLAY_QUEUED, RECOVERED
}
