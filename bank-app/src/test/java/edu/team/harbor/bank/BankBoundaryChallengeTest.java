package edu.team.harbor.bank;

import edu.team.harbor.bank.model.*;
import edu.team.harbor.bank.repository.*;
import edu.team.harbor.bank.service.BankService;
import edu.team.harbor.contracts.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Tutorial-style services and existing ORM records remain the system under test. */
@Tag("challenge")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.datasource.url=jdbc:h2:mem:bank-challenge;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "INTERNAL_SERVICE_TOKEN=challenge-test-only", "harbor.demo-seed.enabled=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BankBoundaryChallengeTest {
    @Autowired BankService bank;
    @Autowired AccountRepository accounts;
    @Autowired TransactionRecordRepository records;
    @Autowired PlatformTransactionManager manager;
    @BeforeEach void reset() {
        records.deleteAllInBatch(); accounts.deleteAllInBatch();
        accounts.saveAllAndFlush(List.of(new Account("customer", "AUD", new BigDecimal("100.00")),
                new Account("other", "AUD", new BigDecimal("100.00")), new Account("store", "AUD", BigDecimal.ZERO)));
    }
    TransferCommand payment(String amount) { return new TransferCommand(UUID.randomUUID(), UUID.randomUUID(), "customer", "store", new Money(new BigDecimal(amount), "AUD")); }
    BigDecimal balance(String id) { return accounts.findById(id).orElseThrow().getBalance(); }
    void setBalance(String id, String amount) {
        new TransactionTemplate(manager).executeWithoutResult(tx -> accounts.findById(id).orElseThrow().setBalance(new BigDecimal(amount)));
    }
    void money(String expected, BigDecimal actual) { assertEquals(0, new BigDecimal(expected).compareTo(actual)); }
    void conserved(BigDecimal before) {
        assertEquals(0, before.compareTo(accounts.findAll().stream().map(Account::getBalance).reduce(BigDecimal.ZERO, BigDecimal::add)));
        assertTrue(accounts.findAll().stream().allMatch(account -> account.getBalance().signum() >= 0));
    }
    RefundCommand refund(TransferCommand payment, String reference) {
        return new RefundCommand(UUID.randomUUID(), payment.getOrderRef(), reference, payment.getMoney(), "CANCELLED");
    }

    @ParameterizedTest(name = "B01/B02 amount={0}")
    @CsvSource({"99.99,SUCCEEDED,0.01", "100.00,SUCCEEDED,0.00", "100.01,DECLINED,100.00", "0.01,SUCCEEDED,99.99"})
    void exactFundsAndOneCentBoundaries(String amount, OperationStatus expected, String left) {
        var command = payment(amount); var first = bank.transfer(command);
        assertEquals(expected, first.getStatus()); money(left, balance("customer")); conserved(new BigDecimal("200.00"));
        assertEquals(first.getTransactionRef(), bank.transfer(command).getTransactionRef());
        assertEquals(first.getStatus(), bank.queryTransfer(command.getOperationId()).getStatus()); assertEquals(1, records.count());
    }

    @Test void b10RecipientBalanceLimitCannotCausePartialDebit() {
        setBalance("store", "999999999999999999.98");
        var allowed = payment("0.01"); assertEquals(OperationStatus.SUCCEEDED, bank.transfer(allowed).getStatus());
        money("999999999999999999.99", balance("store"));
        var refused = payment("0.01"); assertEquals("BALANCE_LIMIT_EXCEEDED", bank.transfer(refused).getReasonCode());
        money("99.99", balance("customer")); money("999999999999999999.99", balance("store"));
    }

    @Test void b13DeclinedPaymentDoesNotChangeAfterBalanceTopUp() {
        var command = payment("100.01"); assertEquals(OperationStatus.DECLINED, bank.transfer(command).getStatus());
        setBalance("customer", "200.00");
        assertEquals(OperationStatus.DECLINED, bank.transfer(command).getStatus()); money("200.00", balance("customer")); money("0.00", balance("store"));
    }

    @ParameterizedTest @ValueSource(strings = {"amount", "currency", "order", "original"})
    void b08InvalidRefundNeverMovesMoney(String mismatch) {
        var command = payment("25.00"); var paid = bank.transfer(command); var refund = refund(command, paid.getTransactionRef());
        switch (mismatch) {
            case "amount" -> refund.setMoney(new Money(new BigDecimal("24.99"), "AUD"));
            case "currency" -> refund.setMoney(new Money(new BigDecimal("25.00"), "USD"));
            case "order" -> refund.setOrderRef(UUID.randomUUID());
            case "original" -> refund.setOriginalTransactionRef("not-a-payment");
            default -> throw new AssertionError(mismatch);
        }
        assertEquals(OperationStatus.DECLINED, bank.refund(refund).getStatus());
        money("75.00", balance("customer")); money("25.00", balance("store")); conserved(new BigDecimal("200.00"));
    }

    @Test void b09AndB13DeclinedRefundRemainsVisibleAfterStoreRecoversFunds() {
        var command = payment("25.00"); var paid = bank.transfer(command); setBalance("store", "0.00");
        var refund = refund(command, paid.getTransactionRef());
        assertEquals("INSUFFICIENT_FUNDS", bank.refund(refund).getReasonCode());
        setBalance("store", "25.00");
        assertEquals(OperationStatus.DECLINED, bank.refund(refund).getStatus());
        assertEquals(OperationStatus.DECLINED, bank.queryRefund(refund.getOperationId()).getStatus());
        money("75.00", balance("customer")); money("25.00", balance("store"));
    }

    @Test @Timeout(30) void b05ConcurrentDifferentOrdersConserveAllAccounts() throws Exception {
        var pool = Executors.newFixedThreadPool(8); var start = new CountDownLatch(1);
        var calls = new ArrayList<Future<OperationStatus>>();
        try {
            for (int i = 0; i < 8; i++) { var command = payment("25.00"); calls.add(pool.submit(() -> { start.await(); return bank.transfer(command).getStatus(); })); }
            start.countDown(); int successes = 0;
            for (var future : calls) if (future.get(20, TimeUnit.SECONDS) == OperationStatus.SUCCEEDED) successes++;
            assertEquals(4, successes); assertEquals(8, records.count()); money("0.00", balance("customer")); money("100.00", balance("store")); conserved(new BigDecimal("200.00"));
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test @Timeout(30) void b07CompetingRefundsAndAnotherCustomerPaymentConserveMoney() throws Exception {
        var command = payment("25.00"); var paid = bank.transfer(command);
        var a = refund(command, paid.getTransactionRef()); var b = refund(command, paid.getTransactionRef());
        var other = payment("50.00"); other.setFromAccount("other");
        var pool = Executors.newFixedThreadPool(3); var start = new CountDownLatch(1);
        try {
            var one = pool.submit(() -> { start.await(); return bank.refund(a); });
            var two = pool.submit(() -> { start.await(); return bank.refund(b); });
            var three = pool.submit(() -> { start.await(); return bank.transfer(other); }); start.countDown();
            var results = List.of(one.get(20, TimeUnit.SECONDS), two.get(20, TimeUnit.SECONDS));
            assertEquals(1, results.stream().filter(result -> result.getStatus() == OperationStatus.SUCCEEDED).count());
            assertEquals(OperationStatus.SUCCEEDED, three.get(20, TimeUnit.SECONDS).getStatus());
            conserved(new BigDecimal("200.00")); money("100.00", balance("customer")); money("50.00", balance("other"));
        } finally { start.countDown(); pool.shutdownNow(); assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS)); }
    }

    @Test void b11RefundRollbackCannotCommitOneSideOrConsumeRefundEligibility() {
        var command = payment("25.00"); var paid = bank.transfer(command); var refund = refund(command, paid.getTransactionRef());
        new TransactionTemplate(manager).executeWithoutResult(tx -> { bank.refund(refund); tx.setRollbackOnly(); });
        assertEquals(OperationStatus.NOT_FOUND, bank.queryRefund(refund.getOperationId()).getStatus());
        money("75.00", balance("customer")); money("25.00", balance("store"));
        assertEquals(OperationStatus.SUCCEEDED, bank.refund(refund).getStatus()); conserved(new BigDecimal("200.00"));
    }
}
