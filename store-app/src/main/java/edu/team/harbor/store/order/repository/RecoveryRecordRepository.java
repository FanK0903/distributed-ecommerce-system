package edu.team.harbor.store.order.repository;
import edu.team.harbor.store.order.model.RecoveryRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface RecoveryRecordRepository extends JpaRepository<RecoveryRecord, UUID> {
    Optional<RecoveryRecord> findByKindAndResourceId(String kind, UUID resourceId);
}
