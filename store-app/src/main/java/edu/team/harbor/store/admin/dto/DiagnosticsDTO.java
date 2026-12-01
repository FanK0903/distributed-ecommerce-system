package edu.team.harbor.store.admin.dto;

import java.time.Instant;
import java.util.*;
import edu.team.harbor.store.admin.model.AdminAction;

public class DiagnosticsDTO {
    public record Summary(UUID id,String product,int quantity,String status,String step,String attentionCode,long sagaVersion,Instant createdAt) { }
    public record Operation(UUID id,long version,String type,String state,int attempts,String attentionCode,Instant nextAttemptAt,Instant leaseUntil,List<Attempt> attemptsHistory) { }
    public record Attempt(String state,String reasonCode,boolean applied,Instant createdAt) { }
    public record History(String fromStatus,String toStatus,String reason,Instant createdAt) { }
    public record Order(Summary summary,List<Operation> operations,List<History> history) { }
    public record Message(UUID id,long version,String kind,UUID messageId,String state,int attempts,String attentionCode,Instant createdAt) { }
    public record Messages(edu.team.harbor.store.dto.PageDTO<Message> outbox,edu.team.harbor.store.dto.PageDTO<Message> failures) { }
    public record Audit(UUID requestId,UUID actorId,UUID orderId,UUID resourceId,String action,String previousState,String nextState,String reason,Instant createdAt) {
        public Audit(AdminAction row) { this(row.getRequestId(),row.getActorId(),row.getOrderId(),row.getResourceId(),row.getAction(),row.getPreviousState(),row.getNextState(),row.getReason(),row.getCreatedAt()); }
    }
}
