package edu.team.harbor.store.order.integration;

import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.IntegrationProperties;
import edu.team.harbor.store.order.service.port.BankPort;
import org.springframework.stereotype.Component;
import java.util.UUID;

@Component
public class BankClient implements BankPort {
    private final RemoteHttpClient http;
    private final IntegrationProperties properties;
    public BankClient(RemoteHttpClient http, IntegrationProperties properties) { this.http = http; this.properties = properties; }
    public TransferResult transferFunds(TransferCommand command) {
        return http.call(properties.getBankBaseUrl(), "/internal/v1/transfers/" + command.getOperationId(), command, TransferResult.class, result -> {
            http.require(command.getOperationId().equals(result.getOperationId()));
            if (result.getStatus() == OperationStatus.SUCCEEDED) http.require(command.getMoney().getAmount().compareTo(result.getMoney().getAmount()) == 0
                    && command.getMoney().getCurrency().equals(result.getMoney().getCurrency()));
        });
    }
    public TransferResult queryTransfer(UUID id) {
        return http.call(properties.getBankBaseUrl(), "/internal/v1/transfers/" + id, null, TransferResult.class, result -> http.require(id.equals(result.getOperationId())));
    }
    public RefundResult refundPayment(RefundCommand command) {
        return http.call(properties.getBankBaseUrl(), "/internal/v1/refunds/" + command.getOperationId(), command, RefundResult.class, result -> {
            http.require(command.getOperationId().equals(result.getOperationId()));
            if (result.getStatus() == OperationStatus.SUCCEEDED) http.require(command.getOriginalTransactionRef().equals(result.getOriginalTransactionRef()));
        });
    }
    public RefundResult queryRefund(UUID id) {
        return http.call(properties.getBankBaseUrl(), "/internal/v1/refunds/" + id, null, RefundResult.class, result -> http.require(id.equals(result.getOperationId())));
    }
}
