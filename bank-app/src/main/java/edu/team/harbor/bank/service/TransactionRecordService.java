package edu.team.harbor.bank.service;

import edu.team.harbor.bank.model.Account;
import edu.team.harbor.bank.model.TransactionRecord;
import edu.team.harbor.bank.repository.AccountRepository;
import edu.team.harbor.bank.repository.TransactionRecordRepository;
import edu.team.harbor.contracts.RefundCommand;
import edu.team.harbor.contracts.TransferCommand;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static edu.team.harbor.bank.model.TransactionRecord.Type.*;
import static edu.team.harbor.contracts.OperationStatus.*;

// Adapted from tutorial 3: update both balances and save a transaction together.
@Service
public class TransactionRecordService {

    private static final BigDecimal MAX_BALANCE = new BigDecimal("999999999999999999.99");
    private final AccountRepository accounts;
    private final TransactionRecordRepository records;

    public TransactionRecordService(AccountRepository accounts, TransactionRecordRepository records) {
        this.accounts = accounts;
        this.records = records;
    }

    @Transactional
    public TransactionRecord transfer(TransferCommand command) {
        var record = new TransactionRecord(PAYMENT, command.getOperationId(), command.getOrderRef(),
                command.getMoney().getAmount(), command.getMoney().getCurrency());
        record.setFromAccount(command.getFromAccount());
        record.setToAccount(command.getStoreAccount());
        // The unique operation key is claimed before any balance changes.
        records.saveAndFlush(record);
        return moveMoney(record);
    }

    @Transactional
    public TransactionRecord refund(RefundCommand command) {
        var record = new TransactionRecord(REFUND, command.getOperationId(), command.getOrderRef(),
                command.getMoney().getAmount(), command.getMoney().getCurrency());
        record.setOriginalTransactionRef(command.getOriginalTransactionRef());
        record.setRequestReason(command.getReasonCode());
        records.saveAndFlush(record);

        // Lock the payment so even different refund IDs cannot refund it twice.
        var payment = records.findByTransactionRefForUpdate(command.getOriginalTransactionRef())
                .orElse(null);
        if (payment == null || payment.getType() != PAYMENT || payment.getStatus() != SUCCEEDED) {
            return decline(record, "ORIGINAL_PAYMENT_NOT_FOUND");
        }
        if (!payment.getOrderRef().equals(record.getOrderRef())
                || payment.getAmount().compareTo(record.getAmount()) != 0
                || !payment.getCurrency().equals(record.getCurrency())) {
            return decline(record, "REFUND_DETAILS_MISMATCH");
        }
        if (records.existsByTypeAndOriginalTransactionRefAndStatus(
                REFUND, payment.getTransactionRef(), SUCCEEDED)) {
            return decline(record, "ALREADY_REFUNDED");
        }

        record.setFromAccount(payment.getToAccount());
        record.setToAccount(payment.getFromAccount());
        return moveMoney(record);
    }

    private TransactionRecord moveMoney(TransactionRecord record) {
        String fromId = record.getFromAccount();
        String toId = record.getToAccount();
        boolean fromFirst = fromId.compareTo(toId) < 0;

        // All payments and refunds lock accounts in the same order.
        Account first = accounts.findByIdForUpdate(fromFirst ? fromId : toId).orElse(null);
        Account second = accounts.findByIdForUpdate(fromFirst ? toId : fromId).orElse(null);
        Account from = fromFirst ? first : second;
        Account to = fromFirst ? second : first;

        if (from == null || to == null) {
            return decline(record, "ACCOUNT_NOT_FOUND");
        }
        if (!record.getCurrency().equals(from.getCurrency())
                || !record.getCurrency().equals(to.getCurrency())) {
            return decline(record, "CURRENCY_MISMATCH");
        }
        BigDecimal amount = record.getAmount();
        if (from.getBalance().compareTo(amount) < 0) {
            return decline(record, "INSUFFICIENT_FUNDS");
        }
        BigDecimal newBalance = to.getBalance().add(amount);
        if (newBalance.compareTo(MAX_BALANCE) > 0) {
            return decline(record, "BALANCE_LIMIT_EXCEEDED");
        }

        from.setBalance(from.getBalance().subtract(amount));
        to.setBalance(newBalance);
        record.setTransactionRef(UUID.randomUUID().toString());
        record.setStatus(SUCCEEDED);
        record.setCompletedAt(Instant.now());
        return record;
    }

    private TransactionRecord decline(TransactionRecord record, String reason) {
        record.setStatus(DECLINED);
        record.setReasonCode(reason);
        record.setCompletedAt(Instant.now());
        return record;
    }
}
