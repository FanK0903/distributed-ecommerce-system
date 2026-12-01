package edu.team.harbor.store.order.service.port;

import edu.team.harbor.contracts.*;
import java.util.UUID;
import java.util.List;

/** Capability boundary only; provider implementations belong to later milestones. */
public interface DeliveryPort {
    DeliveryReceipt queryControl(UUID requestId, UUID operationId);
    DeliveryReceipt requestDelivery(DeliveryRequest request);
    DeliveryReceipt queryDelivery(UUID requestId);
    List<DeliveryStageChanged> listDeliveryEvents(UUID requestId, long afterSequence);
    DeliveryReceipt confirmInventoryReady(UUID requestId, DeliveryControlCommand command);
    DeliveryReceipt abortIfUnaccepted(UUID requestId, DeliveryControlCommand command);
    DeliveryReceipt stopForSystemFailure(UUID requestId, DeliveryControlCommand command);
}
