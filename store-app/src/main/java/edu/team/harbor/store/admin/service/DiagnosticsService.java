package edu.team.harbor.store.admin.service;

import edu.team.harbor.store.admin.dto.DiagnosticsDTO.*;
import edu.team.harbor.store.admin.repository.AdminActionRepository;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.repository.*;
import edu.team.harbor.store.messaging.repository.*;
import edu.team.harbor.store.dto.PageDTO;
import edu.team.harbor.store.catalog.service.ProductService;
import edu.team.harbor.store.errors.StoreException;
import org.springframework.http.HttpStatus;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.UUID;

// Tutorial-8 Service/Repository DTO mapping, with bounded pages and no payload/credential exposure.
@Service
@PreAuthorize("hasRole('ADMIN')")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class DiagnosticsService {
    private final AdminIdentity identity;
    private final StoreOrderRepository orders;
    private final OrderSagaRepository sagas;
    private final ExternalOperationRepository operations;
    private final OperationAttemptRepository attempts;
    private final OrderHistoryRepository history;
    private final OutboxMessageRepository outbox;
    private final MessageFailureRepository failures;
    private final AdminActionRepository actions;
    public DiagnosticsService(AdminIdentity identity,StoreOrderRepository orders,OrderSagaRepository sagas,ExternalOperationRepository operations,
            OperationAttemptRepository attempts,OrderHistoryRepository history,OutboxMessageRepository outbox,MessageFailureRepository failures,AdminActionRepository actions) {
        this.identity=identity;this.orders=orders;this.sagas=sagas;this.operations=operations;this.attempts=attempts;this.history=history;this.outbox=outbox;this.failures=failures;this.actions=actions;
    }
    public PageDTO<Summary> orders(int page) {
        identity.current();return PageDTO.from(orders.findAll(ProductService.pageRequest(page,20,Sort.by(Sort.Direction.DESC,"createdAt","id"))).map(this::summary));
    }
    private Summary summary(StoreOrder order) {
        var saga=sagas.findByOrderId(order.getId()).orElseThrow();
        return new Summary(order.getId(),order.getProductNameSnapshot(),order.getQuantity(),order.getStatus().name(),saga.getStep().name(),saga.getLastErrorCode(),saga.getVersion(),order.getCreatedAt());
    }
    public Order order(UUID id) {
        identity.current();var order=orders.findById(id).orElseThrow(()->new StoreException("ORDER_NOT_FOUND","Order was not found.",HttpStatus.NOT_FOUND,null,false,true));
        var operationRows=operations.findByOrderId(id).stream().map(o->new Operation(o.getOperationId(),o.getVersion(),o.getType().name(),o.getState().name(),o.getAttempts(),o.getLastErrorCode(),o.getNextAttemptAt(),o.getLeaseUntil(),
                attempts.findTop50ByOperationIdOrderByCreatedAtDesc(o.getOperationId()).stream().map(a->new Attempt(a.getState().name(),a.getReasonCode(),a.isApplied(),a.getCreatedAt())).toList())).toList();
        var historyRows=history.findTop100ByOrderIdOrderByCreatedAtDesc(id).stream().map(h->new History(h.getOldStatus()==null?null:h.getOldStatus().name(),h.getNewStatus().name(),h.getReasonCode(),h.getCreatedAt())).toList();
        return new Order(summary(order),operationRows,historyRows);
    }
    public Messages messages(int page) {
        identity.current();var pageable=ProductService.pageRequest(page,20,Sort.by(Sort.Direction.DESC,"createdAt","id"));
        return new Messages(PageDTO.from(outbox.findAll(pageable).map(o->new Message(o.getId(),o.getVersion(),"OUTBOX",o.getMessageId(),o.getState().name(),o.getAttempts(),o.getLastErrorCode(),o.getCreatedAt()))),
                PageDTO.from(failures.findAll(pageable).map(f->new Message(f.getId(),f.getVersion(),"FAILURE",f.getMessageId(),f.getState().name(),f.getAttempts(),f.getLastErrorCode(),f.getCreatedAt()))));
    }
    public PageDTO<Audit> audits(int page) {
        identity.current();return PageDTO.from(actions.findAll(ProductService.pageRequest(page,20,Sort.by(Sort.Direction.DESC,"createdAt","id"))).map(Audit::new));
    }
}
