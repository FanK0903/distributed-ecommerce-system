package edu.team.harbor.bank.config;

import edu.team.harbor.bank.model.Account;
import edu.team.harbor.bank.repository.AccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;

@Component
@ConditionalOnProperty(
        name="harbor.demo-seed.enabled",
        havingValue="true"
)
public class BankDemoDataInitializer implements CommandLineRunner{
    private static final Logger LOGGER = LoggerFactory.getLogger(BankDemoDataInitializer.class);

    private final AccountRepository accounts;
    public BankDemoDataInitializer(AccountRepository accounts) {
        this.accounts = accounts;
    }
    @Override
    @Transactional
    public void run(String... args) {
        int inserted=0;
        inserted+=createIfMissing("customer-account","1000.00");
        inserted+=createIfMissing("customer2-account","5.00");
        inserted+=createIfMissing("store-account","0.00");
        LOGGER.info("eventType=BANK_DEMO_SEED insertedAccounts={}",inserted);
    }

    private int createIfMissing(String accountId, String initialBalance) {
        if (accounts.existsById(accountId)) {
            return 0;
        }
        Account account =new Account(accountId,"AUD",new BigDecimal(initialBalance));
        accounts.save(account);
        return 1;
    }
}
