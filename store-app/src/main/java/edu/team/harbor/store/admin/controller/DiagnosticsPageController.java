package edu.team.harbor.store.admin.controller;

import edu.team.harbor.store.admin.dto.AdminActionRequest;
import edu.team.harbor.store.admin.service.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import java.util.UUID;

@Controller
@RequestMapping("/internal/diagnostics")
public class DiagnosticsPageController {
    private final DiagnosticsService diagnostics;
    private final AdminActionService actions;
    public DiagnosticsPageController(DiagnosticsService diagnostics,AdminActionService actions){this.diagnostics=diagnostics;this.actions=actions;}
    @GetMapping public String list(@RequestParam(defaultValue="0") int page,Model model){model.addAttribute("orders",diagnostics.orders(page));return "admin-orders";}
    @GetMapping("/orders/{id}") public String order(@PathVariable UUID id,Model model){model.addAttribute("diagnostic",diagnostics.order(id));return "admin-order";}
    @GetMapping("/messages") public String messages(@RequestParam(defaultValue="0") int page,Model model){model.addAttribute("messages",diagnostics.messages(page));return "admin-messages";}
    @GetMapping("/actions") public String audits(@RequestParam(defaultValue="0") int page,Model model){model.addAttribute("actions",diagnostics.audits(page));return "admin-actions";}
    @PostMapping("/orders/{id}/retry-stock-scan") public String stock(@PathVariable UUID id,@RequestParam UUID requestId,@RequestParam long expectedVersion,@RequestParam String reason,RedirectAttributes flash){return action("RETRY_STOCK_SCAN",id,requestId,expectedVersion,reason,flash);}
    @PostMapping("/operations/{id}/reconcile") public String reconcile(@PathVariable UUID id,@RequestParam UUID requestId,@RequestParam long expectedVersion,@RequestParam String reason,RedirectAttributes flash){return action("RECONCILE_OPERATION",id,requestId,expectedVersion,reason,flash);}
    @PostMapping("/outbox/{id}/replay") public String outbox(@PathVariable UUID id,@RequestParam UUID requestId,@RequestParam long expectedVersion,@RequestParam String reason,RedirectAttributes flash){return action("REPLAY_OUTBOX",id,requestId,expectedVersion,reason,flash);}
    @PostMapping("/failures/{id}/replay") public String failure(@PathVariable UUID id,@RequestParam UUID requestId,@RequestParam long expectedVersion,@RequestParam String reason,RedirectAttributes flash){return action("REPLAY_FAILURE",id,requestId,expectedVersion,reason,flash);}
    private String action(String action,UUID id,UUID requestId,long version,String reason,RedirectAttributes flash){
        actions.perform(action,id,new AdminActionRequest(requestId,version,reason));flash.addFlashAttribute("notice","Action queued. Provider effects still require confirmation.");return "redirect:/internal/diagnostics/actions";
    }
}
