package edu.team.harbor.store.auth.controller;

import edu.team.harbor.store.auth.service.HarborUserPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@Controller
public class AuthPageController {
    @GetMapping("/login")
    public String login() { return "login"; }

    @GetMapping("/")
    public String home(jakarta.servlet.http.HttpServletRequest request) { return request.isUserInRole("ADMIN") ? "redirect:/internal/diagnostics" : "redirect:/products"; }

    @GetMapping("/api/v1/session")
    @ResponseBody
    public SessionDTO session(@AuthenticationPrincipal HarborUserPrincipal principal, CsrfToken csrf) {
        return new SessionDTO(principal.getUserId(), principal.getUsername(), csrf.getHeaderName(), csrf.getToken());
    }

    public record SessionDTO(UUID userId, String username, String csrfHeader, String csrfToken) { }
}
