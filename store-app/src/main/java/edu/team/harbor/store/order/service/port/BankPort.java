package edu.team.harbor.store.order.service.port;

import edu.team.harbor.contracts.*;
import java.util.UUID;
import java.util.List;

/** Capability boundary only; provider implementations belong to later milestones. */
public interface BankPort {
    TransferResult transferFunds(TransferCommand command);
    TransferResult queryTransfer(UUID operationId);
    RefundResult refundPayment(RefundCommand command);
    RefundResult queryRefund(UUID operationId);
}
