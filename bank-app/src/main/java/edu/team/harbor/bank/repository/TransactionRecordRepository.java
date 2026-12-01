package edu.team.harbor.bank.repository;

import edu.team.harbor.bank.model.TransactionRecord;
import edu.team.harbor.bank.model.TransactionRecord.Type;
import edu.team.harbor.contracts.OperationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface TransactionRecordRepository extends JpaRepository<TransactionRecord, UUID> {

    Optional<TransactionRecord> findByTypeAndOperationId(Type type, UUID operationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TransactionRecord t where t.transactionRef = :reference")
    Optional<TransactionRecord> findByTransactionRefForUpdate(@Param("reference") String reference);

    boolean existsByTypeAndOriginalTransactionRefAndStatus(
            Type type, String originalTransactionRef, OperationStatus status);
}
