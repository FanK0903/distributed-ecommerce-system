package edu.team.harbor.store.admin.service;

import edu.team.harbor.store.auth.model.UserRole;
import edu.team.harbor.store.auth.service.HarborUserPrincipal;
import edu.team.harbor.store.auth.repository.UserAccountRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import java.util.UUID;

@Component
public class AdminIdentity {
    private final UserAccountRepository users;
    public AdminIdentity(UserAccountRepository users) { this.users=users; }
    public UUID current() {
        var auth=SecurityContextHolder.getContext().getAuthentication();
        if (auth==null || !(auth.getPrincipal() instanceof HarborUserPrincipal principal)) throw new AccessDeniedException("Administrator access required.");
        var account=users.findById(principal.getUserId()).orElseThrow(()->new AccessDeniedException("Administrator access required."));
        if(!account.isEnabled() || account.getRole()!=UserRole.ADMIN)throw new AccessDeniedException("Administrator access required.");
        return account.getId();
    }
}
