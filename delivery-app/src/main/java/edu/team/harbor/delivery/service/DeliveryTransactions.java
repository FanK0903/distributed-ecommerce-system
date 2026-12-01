package edu.team.harbor.delivery.service;

import edu.team.harbor.contracts.*;
import edu.team.harbor.delivery.config.PayloadCodec;
import edu.team.harbor.delivery.errors.DeliveryException;
import edu.team.harbor.delivery.model.*;
import edu.team.harbor.delivery.repository.*;
import org.slf4j.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;

/** Local database arbitration shared by request acceptance, controls and the stage worker. */
@Service
public class DeliveryTransactions {
    private static final Logger log = LoggerFactory.getLogger(DeliveryTransactions.class);
    private final DeliveryPlanRepository plans;
    private final DeliveryControlRepository controls;
    private final DeliveryEventRepository events;
    private final SimulationService simulation;
    private final PayloadCodec codec;
    private final Clock clock;

    public DeliveryTransactions(DeliveryPlanRepository plans, DeliveryControlRepository controls,
            DeliveryEventRepository events, SimulationService simulation, PayloadCodec codec, Clock clock) {
        this.plans = plans;
        this.controls = controls;
        this.events = events;
        this.simulation = simulation;
        this.codec = codec;
        this.clock = clock;
    }

    @Transactional
    public DeliveryReceipt accept(UUID id, DeliveryRequest request) {
        codec.validate(request);
        if (!id.equals(request.getRequestId())) throw new IllegalArgumentException("Request identity mismatch.");
        if (request.getPickups().stream().map(PickupAllocation::getReservationRef).distinct().count() != request.getPickups().size()) {
            throw new IllegalArgumentException("Duplicate reservation references.");
        }
        var plan = lockOrCreate(id, request.getOrderId());
        String fingerprint = codec.fingerprint(request);
        if (plan.getFingerprint() != null && !plan.getFingerprint().equals(fingerprint)) throw new DeliveryException("REQUEST_ID_CONFLICT");
        if (plan.isFenced()) return receipt(plan, OperationStatus.DECLINED, "REQUEST_FENCED", null);
        if (plan.isAccepted()) return codec.read(plan.getAcceptanceJson(), DeliveryReceipt.class);
        var policy = simulation.current();
        plan.setFingerprint(fingerprint);
        plan.setRequestJson(codec.write(request));
        plan.setAccepted(true);
        plan.setStageDelayMs(policy.stageDelayMs());
        plan.setPolicyRevision(policy.revision());
        plan.setPolicyJson(codec.write(policy));
        plan.setLossAtSequence(simulation.sampleLossSequence(policy));
        plan.setPickupScheduledAt(clock.instant().plusMillis(policy.stageDelayMs()));
        append(plan, DeliveryStage.REQUEST_RECEIVED, null);
        var result = receipt(plan, OperationStatus.SUCCEEDED, null, null);
        plan.setAcceptanceJson(codec.write(result));
        return result;
    }

    @Transactional
    public DeliveryReceipt control(UUID id, String action, DeliveryControlCommand command) {
        codec.validate(command);
        var plan = lockOrCreate(id, command.getOrderId());
        String fingerprint = codec.fingerprint(command);
        var existing = controls.findById(command.getOperationId());
        if (existing.isPresent()) {
            var row = existing.get();
            if (!row.getRequestId().equals(id) || !row.getAction().equals(action) || !row.getFingerprint().equals(fingerprint)) {
                throw new DeliveryException("OPERATION_ID_CONFLICT");
            }
            return codec.read(row.getResponseJson(), DeliveryReceipt.class);
        }
        OperationStatus status = OperationStatus.SUCCEEDED;
        String reason = null;
        switch (action) {
            case "ABORT_IF_UNACCEPTED" -> {
                if (plan.isAccepted()) { status = OperationStatus.DECLINED; reason = "ALREADY_ACCEPTED"; }
                else { plan.setFenced(true); plan.setNextStageAt(null); }
            }
            case "SYSTEM_STOP" -> {
                if (plan.getStage() == DeliveryStage.DELIVERED) { status = OperationStatus.DECLINED; reason = "ALREADY_DELIVERED"; }
                else { plan.setFenced(true); plan.setStopped(true); plan.setNextStageAt(null); }
            }
            case "INVENTORY_READY" -> {
                if (!plan.isAccepted() || plan.isFenced() || plan.getStage() == DeliveryStage.LOST) {
                    status = OperationStatus.DECLINED; reason = "REQUEST_NOT_ACTIVE";
                } else {
                    var request = codec.read(plan.getRequestJson(), DeliveryRequest.class);
                    var expected = request.getPickups().stream().map(PickupAllocation::getReservationRef).collect(java.util.stream.Collectors.toSet());
                    if (command.getReservationRefs().size() != expected.size() || !expected.equals(new HashSet<>(command.getReservationRefs()))) {
                        status = OperationStatus.DECLINED; reason = "RESERVATION_REFS_MISMATCH";
                    } else if (!plan.isInventoryReady()) {
                        plan.setInventoryReady(true);
                        plan.setNextStageAt(clock.instant().plusMillis(plan.getStageDelayMs()));
                    }
                }
            }
            default -> throw new IllegalArgumentException("Unknown delivery control.");
        }
        var proof = new DeliveryControlProof(command.getOperationId(), action, plan.isFenced(),
                plan.isStopped(), plan.isPickedUp(), plan.isInventoryReady());
        var result = receipt(plan, status, reason, proof);
        var row = new DeliveryControl();
        row.setOperationId(command.getOperationId());
        row.setRequestId(id);
        row.setAction(action);
        row.setFingerprint(fingerprint);
        row.setResponseJson(codec.write(result));
        controls.saveAndFlush(row);
        log.info("eventType=DELIVERY_CONTROL orderId={} requestId={} operationId={} action={} result={} reason={}",
                plan.getOrderId(), id, command.getOperationId(), action, status, reason);
        return result;
    }

    @Transactional(readOnly = true)
    public DeliveryReceipt query(UUID id) {
        return plans.findById(id).map(p -> receipt(p, p.isAccepted() ? OperationStatus.SUCCEEDED :
                p.isFenced() ? OperationStatus.CANCELLED : OperationStatus.NOT_FOUND, p.isFenced() ? "REQUEST_FENCED" : null, null))
                .orElseGet(() -> new DeliveryReceipt(id, OperationStatus.NOT_FOUND, null, false, null, DeliveryStage.NOT_REQUESTED, "NOT_FOUND"));
    }

    @Transactional(readOnly = true)
    public DeliveryReceipt queryControl(UUID id, UUID operationId) {
        return controls.findById(operationId).filter(c -> c.getRequestId().equals(id))
                .map(c -> codec.read(c.getResponseJson(), DeliveryReceipt.class))
                .orElseThrow(() -> new DeliveryException("NOT_FOUND"));
    }

    @Transactional(readOnly = true)
    public List<DeliveryStageChanged> history(UUID id, long after) {
        if (after < 0) throw new IllegalArgumentException("Negative sequence.");
        return events.findByRequestIdAndSequenceGreaterThanOrderBySequenceAsc(id, after).stream()
                .map(e -> codec.read(e.getPayloadJson(), DeliveryStageChanged.class)).toList();
    }

    @Transactional
    public void advance(UUID id) {
        var plan = plans.lockById(id).orElseThrow();
        Instant now = clock.instant();
        if (!plan.isAccepted() || !plan.isInventoryReady() || plan.isFenced() || plan.getNextStageAt() == null
                || plan.getNextStageAt().isAfter(now)) return;
        DeliveryStage next = switch (plan.getStage()) {
            case REQUEST_RECEIVED -> DeliveryStage.PICKED_UP;
            case PICKED_UP -> DeliveryStage.IN_TRANSIT;
            case IN_TRANSIT -> DeliveryStage.DELIVERED;
            default -> null;
        };
        if (next == null) return;
        if (plan.getLossAtSequence() == plan.getSequence() + 1) next = DeliveryStage.LOST;
        if (next == DeliveryStage.PICKED_UP) plan.setPickedUp(true);
        append(plan, next, next == DeliveryStage.LOST ? "SIMULATED_LOSS" : null);
        plan.setNextStageAt(next == DeliveryStage.DELIVERED || next == DeliveryStage.LOST ? null : now.plusMillis(plan.getStageDelayMs()));
    }

    private DeliveryPlan lockOrCreate(UUID id, UUID orderId) {
        var plan = plans.lockById(id).orElseGet(() -> plans.saveAndFlush(new DeliveryPlan(id, orderId)));
        if (!plan.getOrderId().equals(orderId)) throw new DeliveryException("ORDER_ID_CONFLICT");
        return plan;
    }

    private DeliveryReceipt receipt(DeliveryPlan plan, OperationStatus status, String reason, DeliveryControlProof proof) {
        return new DeliveryReceipt(plan.getRequestId(), status, plan.isAccepted() ? "delivery-" + plan.getRequestId() : null,
                plan.isAccepted() && status == OperationStatus.SUCCEEDED, plan.getPickupScheduledAt(), plan.getStage(), reason, proof);
    }

    private void append(DeliveryPlan plan, DeliveryStage stage, String reason) {
        plan.setStage(stage);
        plan.setSequence(plan.getSequence() + 1);
        Instant now = clock.instant();
        UUID eventId = UUID.randomUUID();
        var payload = new DeliveryStageChanged(eventId, plan.getRequestId(), plan.getOrderId(),
                "delivery-" + plan.getRequestId(), plan.getSequence(), stage, now, true, reason);
        var envelope = new MessageEnvelope<>(eventId, MessageTypes.DELIVERY_STAGE_CHANGED, 1,
                "harbor-delivery", plan.getOrderId().toString(), plan.getRequestId(), now, payload);
        var row = new DeliveryEvent();
        row.setEventId(eventId);
        row.setRequestId(plan.getRequestId());
        row.setOrderId(plan.getOrderId());
        row.setSequence(plan.getSequence());
        row.setPayloadJson(codec.write(payload));
        row.setEnvelopeJson(codec.write(envelope));
        row.setOccurredAt(now);
        row.setNextAttemptAt(now);
        events.save(row);
        log.info("eventType=DELIVERY_STAGE orderId={} requestId={} messageId={} sequence={} stage={} reason={}",
                plan.getOrderId(), plan.getRequestId(), eventId, plan.getSequence(), stage, reason);
    }
}
