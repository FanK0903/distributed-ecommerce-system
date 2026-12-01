package edu.team.harbor.store.auth.service;

import edu.team.harbor.store.auth.model.UserAccount;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import java.util.List;
import java.util.UUID;

public class HarborUserPrincipal extends User {
    private static final long serialVersionUID = 1L;
    private final UUID userId;

    public HarborUserPrincipal(UserAccount account) {
        super(account.getUsername(), account.getPasswordHash(), account.isEnabled(), true, true, true,
                List.of(new SimpleGrantedAuthority("ROLE_" + account.getRole().name())));
        this.userId = account.getId();
    }

    public UUID getUserId() { return userId; }
}
