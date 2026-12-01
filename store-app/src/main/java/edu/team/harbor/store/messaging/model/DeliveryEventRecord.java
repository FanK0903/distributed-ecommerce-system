package edu.team.harbor.store.messaging.model;

import edu.team.harbor.store.model.AuditedEntity;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.contracts.NotificationStatus;
import edu.team.harbor.contracts.NotificationType;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.*;
import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "delivery_event_record", uniqueConstraints = {@UniqueConstraint(columnNames = {"event_id"}), @UniqueConstraint(columnNames = {"delivery_ref", "sequence"})})
public class DeliveryEventRecord extends AuditedEntity {
    @NotNull @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private StoreOrder order;

    @NotNull @Column(name = "event_id", updatable = false, nullable = false)
    private UUID eventId;

    @NotNull @Column(name = "request_id", updatable = false, nullable = false)
    private UUID requestId;

    @NotNull @Column(name = "delivery_ref", updatable = false, nullable = false, length = 255)
    private String deliveryRef;

    @Column(name = "sequence", updatable = false, nullable = false)
    private long sequence;

    @NotNull @Column(name = "payload_json", updatable = false, nullable = false, columnDefinition = "text")
    private String payloadJson;

    @NotNull @Column(name = "fingerprint", updatable = false, nullable = false, length = 64)
    private String fingerprint;

    @Column(name = "applied", nullable = false)
    private boolean applied;
}
