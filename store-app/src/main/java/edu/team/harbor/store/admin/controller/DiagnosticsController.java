package edu.team.harbor.store.admin.controller;

import edu.team.harbor.store.admin.dto.*;
import edu.team.harbor.store.admin.service.*;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController
@RequestMapping("/internal/api")
public class DiagnosticsController {
    private final DiagnosticsService diagnostics;
    private final AdminActionService actions;
    public DiagnosticsController(DiagnosticsService diagnostics,AdminActionService actions){this.diagnostics=diagnostics;this.actions=actions;}
    @GetMapping("/diagnostics/orders") public Object orders(@RequestParam(defaultValue="0") int page){return diagnostics.orders(page);}
    @GetMapping("/diagnostics/orders/{id}") public Object order(@PathVariable UUID id){return diagnostics.order(id);}
    @GetMapping("/diagnostics/messages") public Object messages(@RequestParam(defaultValue="0") int page){return diagnostics.messages(page);}
    @GetMapping("/diagnostics/actions") public Object audits(@RequestParam(defaultValue="0") int page){return diagnostics.audits(page);}
    @PostMapping("/operations/{id}/reconcile") public ResponseEntity<?> reconcile(@PathVariable UUID id,@Valid @RequestBody AdminActionRequest request){return action("RECONCILE_OPERATION",id,request);}
    @PostMapping("/orders/{id}/retry-stock-scan") public ResponseEntity<?> stock(@PathVariable UUID id,@Valid @RequestBody AdminActionRequest request){return action("RETRY_STOCK_SCAN",id,request);}
    @PostMapping("/outbox/{id}/replay") public ResponseEntity<?> outbox(@PathVariable UUID id,@Valid @RequestBody AdminActionRequest request){return action("REPLAY_OUTBOX",id,request);}
    @PostMapping("/failures/{id}/replay") public ResponseEntity<?> failure(@PathVariable UUID id,@Valid @RequestBody AdminActionRequest request){return action("REPLAY_FAILURE",id,request);}
    private ResponseEntity<?> action(String action,UUID id,AdminActionRequest request){return ResponseEntity.accepted().body(actions.perform(action,id,request));}
}
