package edu.team.harbor.delivery.model;

import jakarta.persistence.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;

/** Immutable history and envelope; publication metadata is the durable outbox. */
@Entity
@Table(name = "delivery_event", uniqueConstraints = @UniqueConstraint(columnNames = {"request_id", "sequence"}))
@Getter @Setter @NoArgsConstructor
public class DeliveryEvent {
    @Id private UUID eventId;
    @Version private long version;
    @Column(name = "request_id", nullable = false) private UUID requestId;
    @Column(nullable = false) private UUID orderId;
    @Column(nullable = false) private long sequence;
    @Column(nullable = false, columnDefinition = "text") private String payloadJson;
    @Column(nullable = false, columnDefinition = "text") private String envelopeJson;
    @Column(nullable = false) private Instant occurredAt;
    @Column(nullable = false, length = 24) private String publicationState = "PENDING";
    private int attempts;
    private Instant nextAttemptAt;
    private UUID leaseToken;
    private Instant leaseUntil;
    private Instant publishedAt;
}
