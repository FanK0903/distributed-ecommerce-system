package edu.team.harbor.contracts;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ContractValidationTest {
    private final Validator validator = Validation.byDefaultProvider().configure()
            .messageInterpolator(new ParameterMessageInterpolator()).buildValidatorFactory().getValidator();

    @Test
    void rejectsFractionalCentsAndMalformedCurrency() {
        assertFalse(validator.validate(new Money(new BigDecimal("10.001"), "AUD")).isEmpty());
        assertFalse(validator.validate(new Money(new BigDecimal("10.00"), "aud")).isEmpty());
        assertTrue(validator.validate(new Money(new BigDecimal("10.00"), "AUD")).isEmpty());
        assertTrue(validator.validate(new Money(new BigDecimal("1000000000000.00"), "AUD")).isEmpty());
    }

    @Test
    void validatesTransferBusinessInputsWithoutConfusingZeroWithSuccess() {
        var command = new TransferCommand(UUID.randomUUID(), UUID.randomUUID(), "customer", "store", new Money(BigDecimal.ZERO, "AUD"));
        assertFalse(validator.validate(command).isEmpty());
        command.setMoney(new Money(BigDecimal.ONE, "AUD"));
        command.setStoreAccount("customer");
        assertFalse(validator.validate(command).isEmpty());
    }

    @Test
    void rejectsInconsistentStock() {
        assertFalse(validator.validate(new StockSnapshot(UUID.randomUUID(), UUID.randomUUID(), 3, 4, 0, 0)).isEmpty());
        assertFalse(validator.validate(new StockSnapshot(UUID.randomUUID(), UUID.randomUUID(), 7, 2, 7, 0)).isEmpty());
    }

    @Test
    void deliveryRequiresOneProductCompleteQuantityAndDistinctWarehouses() {
        UUID product = UUID.randomUUID();
        UUID warehouse = UUID.randomUUID();
        var request = new DeliveryRequest(UUID.randomUUID(), UUID.randomUUID(), product, 9,
                List.of(new PickupAllocation(warehouse, product, 4, "r1"), new PickupAllocation(UUID.randomUUID(), product, 5, "r2")),
                new DeliveryAddress("1 Example Street", "Sydney", "2000", "AU"), "customer@example.invalid");
        assertTrue(validator.validate(request).isEmpty());
        request.setQuantity(10);
        assertFalse(validator.validate(request).isEmpty());
        request.setQuantity(9);
        request.setPickups(List.of(new PickupAllocation(warehouse, product, 4, "r1"), new PickupAllocation(warehouse, product, 5, "r2")));
        assertFalse(validator.validate(request).isEmpty());
    }

    @Test
    void successfulResultsMustContainEvidenceButUnknownAndNotFoundNeedNot() {
        var result = new TransferResult(UUID.randomUUID(), OperationStatus.SUCCEEDED, null, null, null);
        assertFalse(validator.validate(result).isEmpty());
        result.setStatus(OperationStatus.UNKNOWN);
        assertTrue(validator.validate(result).isEmpty());
        result.setStatus(OperationStatus.NOT_FOUND);
        assertTrue(validator.validate(result).isEmpty());
        assertFalse(validator.validate(new NotificationResult(UUID.randomUUID(), "order/stage", NotificationStatus.SENT, null, null)).isEmpty());
    }

    @Test
    void roundTripsTypedMessageWithoutLeakingValidationHelperFields() throws Exception {
        var mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        var payload = new TransferCommand(UUID.randomUUID(), UUID.randomUUID(), "customer", "store", new Money(new BigDecimal("20.00"), "AUD"));
        var envelope = new MessageEnvelope<>(UUID.randomUUID(), "transfer.test.v1", 1, "store", "order-123", null, Instant.parse("2026-10-14T00:00:00Z"), payload);
        String json = mapper.writeValueAsString(envelope);
        assertFalse(json.contains("transferValid"));
        var restored = mapper.readValue(json, new TypeReference<MessageEnvelope<TransferCommand>>() { });
        assertEquals(envelope.getMessageId(), restored.getMessageId());
        assertEquals(payload.getMoney().getAmount(), restored.getPayload().getMoney().getAmount());
        assertTrue(validator.validate(restored).isEmpty());
    }
}
