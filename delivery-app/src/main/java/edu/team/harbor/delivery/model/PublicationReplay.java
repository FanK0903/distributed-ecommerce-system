package edu.team.harbor.delivery.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

@Entity @Table(name = "delivery_publication_replay")
@Getter @Setter @NoArgsConstructor
public class PublicationReplay implements Persistable<UUID> {
    @Id private UUID operationId;
    @Column(nullable = false) private UUID eventId;
    @Column(nullable = false, length = 64) private String fingerprint;
    @Column(nullable = false, length = 100) private String actor;
    @Column(nullable = false, length = 255) private String reason;
    private int previousAttempts;
    @Column(nullable = false) private Instant createdAt = Instant.now();
    @Transient private boolean newRecord = true;

    @Override public UUID getId() { return operationId; }
    @Override public boolean isNew() { return newRecord; }
    @PostLoad @PostPersist
    private void markPersisted() { newRecord = false; }
}
