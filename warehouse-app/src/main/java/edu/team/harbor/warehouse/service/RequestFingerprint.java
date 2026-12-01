package edu.team.harbor.warehouse.service;

import edu.team.harbor.contracts.*;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

@Component
public class RequestFingerprint {
    public String reservation(ReservationCommand command) {
        return hash(String.join("|", command.getOperationId().toString(), command.getOrderId().toString(),
                command.getProductId().toString(), Integer.toString(command.getQuantity()),
                Integer.toString(command.getAllocationAttempt())));
    }

    public String mutation(InventoryOperationCommand command, String action) {
        return hash(String.join("|", action, command.getOperationId().toString(),
                command.getOrderId().toString(), command.getReserveOperationId().toString(),
                value(command.getReservationRef()), command.getReasonCode(),
                Boolean.toString(command.isSimulatedRestoration())));
    }

    private String value(String value) { return value == null ? "" : value; }

    private String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
