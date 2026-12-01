package edu.team.harbor.bank.model;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.Check;
import java.math.BigDecimal;
import java.time.Instant;

@Getter
@NoArgsConstructor(access=AccessLevel.PROTECTED)
@Entity
@Table(name="bank_account")
@Check(constraints="balance>=0")
public class Account {
    @Id
    @Column(name="account_id",nullable=false,updatable=false)
    private String accountId;

    @Column(nullable = false,updatable = false,length=3)
    private String currency;

    @Setter
    @Column(nullable = false,precision = 20,scale=2)
    private BigDecimal balance;

    @Version
    @Column(nullable=false)
    private Long version;

    @Column(nullable=false,updatable=false)
    private Instant createdAt;

    @Column(nullable=false)
    private Instant updatedAt;

    public Account(String accountId, String currency, BigDecimal balance) {
        this.accountId=accountId;
        this.currency=currency;
        this.balance = balance;
    }

    @PrePersist
    public void recordCreation() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }
    @PreUpdate
    public void recordUpdate() {
        this.updatedAt = Instant.now();
    }


}
