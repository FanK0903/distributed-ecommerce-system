package edu.team.harbor.store.auth.model;

import edu.team.harbor.store.model.AuditedEntity;
import jakarta.persistence.*;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.Setter;
import lombok.NoArgsConstructor;
import lombok.AccessLevel;
import java.util.UUID;
import java.time.Instant;
import java.math.BigDecimal;


@Getter
@Setter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "user_account")
public class UserAccount extends AuditedEntity {

    @NotBlank @Size(max = 100)
    @Column(nullable = false, length = 100, unique = true)
    private String username;

    @com.fasterxml.jackson.annotation.JsonIgnore
    @NotBlank @Size(max = 255)
    @Pattern(regexp = "([{]bcrypt[}])?[$]2[aby][$][0-9]{2}[$][./A-Za-z0-9]{53}")
    @Column(nullable = false)
    private String passwordHash;

    @NotBlank @Email @Size(max = 254)
    @Column(nullable = false, length = 254)
    private String email;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserRole role;

    @NotBlank @Size(max = 255)
    @Column(nullable = false)
    private String bankAccountRef;

    @Column(nullable = false)
    private boolean enabled = true;



    public UserAccount(String username, String passwordHash, String email, UserRole role, String bankAccountRef) {
        this.username = username;
        this.passwordHash = passwordHash;
        this.email = email;
        this.role = role;
        this.bankAccountRef = bankAccountRef;
    }

}
