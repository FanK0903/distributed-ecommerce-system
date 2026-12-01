package edu.team.harbor.delivery.service;

import edu.team.harbor.contracts.DeliveryStage;
import edu.team.harbor.delivery.config.PayloadCodec;
import edu.team.harbor.delivery.dto.PolicyUpdate;
import edu.team.harbor.delivery.errors.DeliveryException;
import edu.team.harbor.delivery.model.*;
import edu.team.harbor.delivery.repository.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

@Service
public class SimulationService {
    private static final List<DeliveryStage> CHECKPOINTS = List.of(DeliveryStage.REQUEST_RECEIVED,
            DeliveryStage.PICKED_UP, DeliveryStage.IN_TRANSIT, DeliveryStage.DELIVERED);
    private final SimulationPolicyRepository policies;
    private final PolicyChangeRepository changes;
    private final PayloadCodec codec;
    private final boolean controlEnabled;

    public SimulationService(SimulationPolicyRepository policies, PolicyChangeRepository changes,
            PayloadCodec codec, @Value("${harbor.delivery.simulation-control-enabled:false}") boolean controlEnabled) {
        this.policies = policies;
        this.changes = changes;
        this.codec = codec;
        this.controlEnabled = controlEnabled;
    }

    @Transactional(readOnly = true)
    public PolicyView current() { return view(policies.findById(1).orElseThrow(() -> new IllegalStateException("Initialize Delivery schema and policy first."))); }

    @Transactional
    public PolicyView update(PolicyUpdate command) {
        if (!controlEnabled) throw new DeliveryException("SIMULATION_CONTROL_DISABLED");
        codec.validate(command);
        if (!CHECKPOINTS.containsAll(command.stageProbabilities().keySet())
                || (command.forcedLossAfter() != null && !CHECKPOINTS.contains(command.forcedLossAfter()))
                || !Double.isFinite(command.lossProbability())
                || command.stageProbabilities().values().stream().anyMatch(p -> !Double.isFinite(p))) {
            throw new IllegalArgumentException("Unsupported simulation checkpoint.");
        }
        var policy = policies.lockPolicy().orElseThrow();
        String fingerprint = codec.fingerprint(command);
        var previous = changes.findById(command.operationId());
        if (previous.isPresent()) {
            if (!fingerprint.equals(previous.get().getFingerprint())) throw new DeliveryException("OPERATION_ID_CONFLICT");
            return codec.read(previous.get().getAfterJson(), PolicyView.class);
        }
        if (policy.getRevision() != command.expectedRevision()) throw new DeliveryException("POLICY_VERSION_CONFLICT");
        String before = codec.write(view(policy));
        policy.setStageDelayMs(command.stageDelayMs());
        policy.setLossProbability(command.lossProbability());
        policy.setOverridesJson(codec.write(command.stageProbabilities()));
        policy.setForcedLossAfter(command.forcedLossAfter() == null ? null : command.forcedLossAfter().name());
        policies.flush();
        var result = view(policy);
        var audit = new PolicyChange();
        audit.setOperationId(command.operationId());
        audit.setFingerprint(fingerprint);
        audit.setActor(command.actor());
        audit.setReason(command.reason());
        audit.setBeforeJson(before);
        audit.setAfterJson(codec.write(result));
        changes.save(audit);
        return result;
    }

    public int sampleLossSequence(PolicyView policy) {
        if (policy.forcedLossAfter() != null) {
            return Math.min(CHECKPOINTS.indexOf(DeliveryStage.valueOf(policy.forcedLossAfter())) + 2, 4);
        }
        for (int i = 0; i < CHECKPOINTS.size(); i++) {
            var stage = CHECKPOINTS.get(i);
            double probability = policy.stageProbabilities().getOrDefault(stage.name(), policy.lossProbability());
            if (ThreadLocalRandom.current().nextDouble() < probability) {
                return Math.min(i + 2, 4);
            }
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    private PolicyView view(SimulationPolicy policy) {
        return new PolicyView(policy.getRevision(), policy.getStageDelayMs(), policy.getLossProbability(),
                codec.read(policy.getOverridesJson(), Map.class), policy.getForcedLossAfter());
    }

    public record PolicyView(long revision, long stageDelayMs, double lossProbability,
            Map<String, Double> stageProbabilities, String forcedLossAfter) {
    }
}
