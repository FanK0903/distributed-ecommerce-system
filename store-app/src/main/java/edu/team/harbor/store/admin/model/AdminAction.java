package edu.team.harbor.store.admin.model;

import edu.team.harbor.store.model.AuditedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.util.UUID;

@Getter @Setter @NoArgsConstructor @Entity
@Table(name="admin_action", indexes=@Index(name="idx_admin_action_created",columnList="created_at"))
public class AdminAction extends AuditedEntity {
    @Column(nullable=false,unique=true,updatable=false) private UUID requestId;
    @Column(nullable=false,updatable=false) private UUID actorId;
    @Column(updatable=false) private UUID orderId;
    @Column(nullable=false,updatable=false) private UUID resourceId;
    @Column(nullable=false,updatable=false,length=30) private String action;
    @Column(nullable=false,updatable=false,length=30) private String previousState;
    @Column(nullable=false,updatable=false,length=30) private String nextState;
    @Column(nullable=false,updatable=false,length=200) private String reason;
    @Column(nullable=false,updatable=false,length=64) private String fingerprint;
}
