package edu.team.harbor.bank.service;

import edu.team.harbor.bank.model.TransactionRecord;
import edu.team.harbor.bank.repository.TransactionRecordRepository;
import edu.team.harbor.contracts.*;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Validator;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.UUID;

import static edu.team.harbor.bank.model.TransactionRecord.Type.*;
import static edu.team.harbor.contracts.OperationStatus.*;

@Service
public class BankService {

    private final TransactionRecordRepository records;
    private final TransactionRecordService transactions;
    private final Validator validator;

    public BankService(TransactionRecordRepository records,
                       TransactionRecordService transactions, Validator validator) {
        this.records = records;
        this.transactions = transactions;
        this.validator = validator;
    }

    public TransferResult transfer(TransferCommand command) {
        validate(command);
        var record = records.findByTypeAndOperationId(PAYMENT, command.getOperationId()).orElse(null);
        if (record == null) {
            try {
                record = transactions.transfer(command);
            } catch (DataIntegrityViolationException exception) {
                // The competing transaction has finished; our failed transaction has rolled back.
                record = records.findByTypeAndOperationId(PAYMENT, command.getOperationId())
                        .orElseThrow(() -> exception);
            }
        }
        if (!record.getOrderRef().equals(command.getOrderRef())
                || !record.getFromAccount().equals(command.getFromAccount())
                || !record.getToAccount().equals(command.getStoreAccount())
                || record.getAmount().compareTo(command.getMoney().getAmount()) != 0
                || !record.getCurrency().equals(command.getMoney().getCurrency())) {
            return new TransferResult(command.getOperationId(), DECLINED,
                    null, null, "OPERATION_ID_CONFLICT");
        }
        return transferResult(record);
    }

    public RefundResult refund(RefundCommand command) {
        validate(command);
        var record = records.findByTypeAndOperationId(REFUND, command.getOperationId()).orElse(null);
        if (record == null) {
            try {
                record = transactions.refund(command);
            } catch (DataIntegrityViolationException exception) {
                record = records.findByTypeAndOperationId(REFUND, command.getOperationId())
                        .orElseThrow(() -> exception);
            }
        }
        if (!record.getOrderRef().equals(command.getOrderRef())
                || !record.getOriginalTransactionRef().equals(command.getOriginalTransactionRef())
                || record.getAmount().compareTo(command.getMoney().getAmount()) != 0
                || !record.getCurrency().equals(command.getMoney().getCurrency())
                || !record.getRequestReason().equals(command.getReasonCode())) {
            return new RefundResult(command.getOperationId(), DECLINED, null,
                    command.getOriginalTransactionRef(), "OPERATION_ID_CONFLICT");
        }
        return refundResult(record);
    }

    public TransferResult queryTransfer(UUID operationId) {
        var record = records.findByTypeAndOperationId(PAYMENT, operationId).orElse(null);
        return record == null ? new TransferResult(operationId, NOT_FOUND, null, null, null)
                : transferResult(record);
    }

    public RefundResult queryRefund(UUID operationId) {
        var record = records.findByTypeAndOperationId(REFUND, operationId).orElse(null);
        return record == null ? new RefundResult(operationId, NOT_FOUND, null, null, null)
                : refundResult(record);
    }

    private void validate(Object command) {
        if (command == null) {
            throw new IllegalArgumentException("Request is required.");
        }
        var violations = validator.validate(command);
        if (!violations.isEmpty()) {
            throw new ConstraintViolationException(violations);
        }
    }

    private TransferResult transferResult(TransactionRecord record) {
        return new TransferResult(record.getOperationId(), record.getStatus(), record.getTransactionRef(),
                new Money(record.getAmount(), record.getCurrency()), record.getReasonCode());
    }

    private RefundResult refundResult(TransactionRecord record) {
        return new RefundResult(record.getOperationId(), record.getStatus(), record.getTransactionRef(),
                record.getOriginalTransactionRef(), record.getReasonCode());
    }
}
