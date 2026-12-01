package edu.team.harbor.delivery.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.domain.Persistable;

@Entity @Table(name = "delivery_control")
@Getter @Setter @NoArgsConstructor
public class DeliveryControl implements Persistable<UUID> {
    @Id private UUID operationId;
    @Column(nullable = false) private UUID requestId;
    @Column(nullable = false, length = 32) private String action;
    @Column(nullable = false, length = 64) private String fingerprint;
    @Column(nullable = false, columnDefinition = "text") private String responseJson;
    @Column(nullable = false) private Instant createdAt = Instant.now();
    @Transient private boolean newRecord = true;

    @Override public UUID getId() { return operationId; }
    @Override public boolean isNew() { return newRecord; }
    @PostLoad @PostPersist
    private void markPersisted() { newRecord = false; }
}
