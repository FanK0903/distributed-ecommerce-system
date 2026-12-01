package edu.team.harbor.store.order.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.*;
import edu.team.harbor.store.order.service.port.DeliveryPort;
import org.springframework.stereotype.Component;
import java.util.*;

@Component
public class DeliveryClient implements DeliveryPort {
    private final RemoteHttpClient http;
    private final IntegrationProperties properties;
    private final ObjectMapper mapper;
    private final PayloadCodec codec;
    public DeliveryClient(RemoteHttpClient http, IntegrationProperties properties, ObjectMapper mapper, PayloadCodec codec) {
        this.http = http; this.properties = properties; this.mapper = mapper; this.codec = codec;
    }
    public DeliveryReceipt queryControl(UUID request, UUID operation) {
        var result = call(request, "/controls/" + operation, null);
        http.require(result.getControl() != null && operation.equals(result.getControl().getOperationId()));
        return result;
    }
    public DeliveryReceipt requestDelivery(DeliveryRequest request) { return call(request.getRequestId(), "", request); }
    public DeliveryReceipt queryDelivery(UUID id) { return call(id, "", null); }
    public DeliveryReceipt confirmInventoryReady(UUID id, DeliveryControlCommand command) { return call(id, "/inventory-ready", command); }
    public DeliveryReceipt abortIfUnaccepted(UUID id, DeliveryControlCommand command) { return call(id, "/abort-if-unaccepted", command); }
    public DeliveryReceipt stopForSystemFailure(UUID id, DeliveryControlCommand command) { return call(id, "/system-stop", command); }
    public List<DeliveryStageChanged> listDeliveryEvents(UUID id, long after) {
        if (after < 0) throw new IllegalArgumentException("Sequence must be nonnegative.");
        return http.<List<DeliveryStageChanged>>call(properties.getDeliveryBaseUrl(), "/internal/v1/deliveries/" + id + "/events?afterSequence=" + after,
                null, mapper.getTypeFactory().constructCollectionType(List.class, DeliveryStageChanged.class), result -> {
                    long sequence = after;
                    for (DeliveryStageChanged event : result) {
                        codec.validate(event); http.require(id.equals(event.getRequestId()) && event.getSequence() > sequence); sequence = event.getSequence();
                    }
                });
    }
    private DeliveryReceipt call(UUID id, String suffix, Object command) {
        return http.call(properties.getDeliveryBaseUrl(), "/internal/v1/deliveries/" + id + suffix, command, DeliveryReceipt.class,
                result -> http.require(id.equals(result.getRequestId())));
    }
}
