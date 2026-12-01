package edu.team.harbor.store.auth.service;

import edu.team.harbor.store.auth.repository.UserAccountRepository;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;

// Registered in the security chain, not as a second servlet filter.
public class AccountSessionFilter extends OncePerRequestFilter {
    private final UserAccountRepository users;
    public AccountSessionFilter(UserAccountRepository users) { this.users = users; }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof HarborUserPrincipal principal) {
            var account = users.findById(principal.getUserId());
            if (account.isEmpty() || !account.get().isEnabled()
                    || !principal.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_" + account.get().getRole().name()))) {
                if (request.getSession(false) != null) request.getSession(false).invalidate();
                SecurityContextHolder.clearContext();
            }
        }
        chain.doFilter(request, response);
    }
}
