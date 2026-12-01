package edu.team.harbor.store.order.model;

import edu.team.harbor.store.model.AuditedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.util.UUID;
import java.time.Instant;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name="recovery_record", uniqueConstraints=@UniqueConstraint(columnNames={"kind","resource_id"}))
public class RecoveryRecord extends AuditedEntity {
    @Column(nullable=false, updatable=false, length=20) private String kind;
    @Column(nullable=false, updatable=false) private UUID resourceId;
    @Column(nullable=false) private int rounds;
    @Column(nullable=false) private Instant nextAttemptAt = Instant.now();
}
