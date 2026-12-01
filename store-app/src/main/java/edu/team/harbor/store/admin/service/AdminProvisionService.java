package edu.team.harbor.store.admin.service;

import edu.team.harbor.store.auth.model.*;
import edu.team.harbor.store.auth.repository.UserAccountRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import javax.sql.DataSource;

/** Explicit local maintenance only; never registered as a web endpoint or default seed. */
@Service
public class AdminProvisionService {
    private final UserAccountRepository users;
    private final PasswordEncoder encoder;
    private final DataSource datasource;
    public AdminProvisionService(UserAccountRepository users,PasswordEncoder encoder,DataSource datasource){this.users=users;this.encoder=encoder;this.datasource=datasource;}
    @Transactional
    public void provision(String confirmation,String username,String email,String password) throws java.sql.SQLException {
        try(var connection=datasource.getConnection()) {
            if(confirmation==null || !confirmation.startsWith("harbor_store") || !confirmation.equals(connection.getCatalog()))throw new IllegalStateException("Explicit Store database confirmation is required.");
        }
        if(username==null || !username.matches("[A-Za-z0-9._-]{3,100}") || password==null || password.length()<12 || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)throw new IllegalArgumentException("Invalid administrator credentials.");
        var old=users.findByUsername(username);
        if(old.isPresent()) {
            var account=old.get();
            if(account.getRole()!=UserRole.ADMIN || !account.isEnabled() || !encoder.matches(password,account.getPasswordHash()) || !account.getEmail().equals(email))throw new IllegalStateException("Existing account differs; no role/password was changed.");
            return;
        }
        users.saveAndFlush(new UserAccount(username,encoder.encode(password),email,UserRole.ADMIN,"not-applicable"));
    }
}
