package edu.team.harbor.bank.controller;

import edu.team.harbor.bank.service.BankService;
import edu.team.harbor.contracts.*;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestController
@RequestMapping("/internal/v1")
public class BankController {

    private static final Logger LOGGER = LoggerFactory.getLogger(BankController.class);
    private final BankService bank;

    public BankController(BankService bank) {
        this.bank = bank;
    }

    @PutMapping("/transfers/{operationId}")
    public TransferResult transfer(@PathVariable("operationId") UUID operationId,
                                   @Valid @RequestBody TransferCommand command) {
        checkId(operationId, command.getOperationId());
        var result = bank.transfer(command);
        LOGGER.info("eventType=BANK_PAYMENT operationId={} orderRef={} status={} reason={}",
                operationId, command.getOrderRef(), result.getStatus(), result.getReasonCode());
        return result;
    }

    @GetMapping("/transfers/{operationId}")
    public TransferResult queryTransfer(@PathVariable("operationId") UUID operationId) {
        var result = bank.queryTransfer(operationId);
        LOGGER.info("eventType=BANK_PAYMENT_QUERY operationId={} status={}", operationId, result.getStatus());
        return result;
    }

    @PutMapping("/refunds/{operationId}")
    public RefundResult refund(@PathVariable("operationId") UUID operationId,
                               @Valid @RequestBody RefundCommand command) {
        checkId(operationId, command.getOperationId());
        var result = bank.refund(command);
        LOGGER.info("eventType=BANK_REFUND operationId={} orderRef={} status={} reason={}",
                operationId, command.getOrderRef(), result.getStatus(), result.getReasonCode());
        return result;
    }

    @GetMapping("/refunds/{operationId}")
    public RefundResult queryRefund(@PathVariable("operationId") UUID operationId) {
        var result = bank.queryRefund(operationId);
        LOGGER.info("eventType=BANK_REFUND_QUERY operationId={} status={}", operationId, result.getStatus());
        return result;
    }

    private void checkId(UUID pathId, UUID bodyId) {
        if (!pathId.equals(bodyId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Path and body operation IDs must match.");
        }
    }
}
