package edu.team.harbor.email.maintenance.model;
import edu.team.harbor.email.model.AuditedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.util.UUID;
@Entity @Getter @Setter @NoArgsConstructor
@Table(name="email_maintenance_action")
public class EmailMaintenanceAction extends AuditedEntity {
    @Column(nullable=false,updatable=false,unique=true) private UUID requestId;
    @Column(nullable=false,updatable=false) private UUID resourceId;
    @Column(nullable=false,updatable=false,length=40) private String action;
    @Column(nullable=false,updatable=false,length=100) private String actor;
    @Column(nullable=false,updatable=false,length=200) private String reason;
    @Column(nullable=false,updatable=false,length=64) private String fingerprint;
    @Column(nullable=false,updatable=false,length=30) private String previousState;
    @Column(nullable=false,updatable=false,length=30) private String nextState;
}
