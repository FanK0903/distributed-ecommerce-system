package edu.team.harbor.bank;

import edu.team.harbor.bank.model.*;
import edu.team.harbor.bank.repository.*;
import edu.team.harbor.bank.service.BankService;
import edu.team.harbor.contracts.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "spring.datasource.url=jdbc:h2:mem:bank-component;MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "spring.datasource.driver-class-name=org.h2.Driver",
    "spring.datasource.username=sa", "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop",
    "INTERNAL_SERVICE_TOKEN=component-test-only", "harbor.demo-seed.enabled=false"})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BankComponentTest {
    @Autowired BankService bank;
    @Autowired AccountRepository accounts;
    @Autowired TransactionRecordRepository records;
    @Autowired PlatformTransactionManager manager;
    @BeforeEach void reset() {
        records.deleteAllInBatch(); accounts.deleteAllInBatch();
        accounts.saveAll(List.of(new Account("customer", "AUD", new BigDecimal("100.00")), new Account("store", "AUD", BigDecimal.ZERO)));
    }
    TransferCommand payment(String amount) { return new TransferCommand(UUID.randomUUID(), UUID.randomUUID(), "customer", "store", new Money(new BigDecimal(amount), "AUD")); }
    @Test void paymentReplayAndChangedContentDoNotDebitAgain() {
        var c = payment("25.00"); var first = bank.transfer(c);
        assertEquals(OperationStatus.SUCCEEDED, first.getStatus()); assertEquals(first.getTransactionRef(), bank.transfer(c).getTransactionRef());
        c.setMoney(new Money(new BigDecimal("26.00"), "AUD"));
        assertEquals("OPERATION_ID_CONFLICT", bank.transfer(c).getReasonCode());
        assertEquals(0, new BigDecimal("75.00").compareTo(accounts.findById("customer").orElseThrow().getBalance())); assertEquals(1, records.count());
    }
    @Test void declinedOutcomeRemainsQueryableAndStable() {
        var c = payment("101.00"); assertEquals(OperationStatus.DECLINED, bank.transfer(c).getStatus());
        assertEquals("INSUFFICIENT_FUNDS", bank.queryTransfer(c.getOperationId()).getReasonCode());
        assertEquals(OperationStatus.DECLINED, bank.transfer(c).getStatus()); assertEquals(1, records.count());
    }
    @Test void competingRefundIdsRefundOnlyOnce() throws Exception {
        var c = payment("25.00"); var paid = bank.transfer(c);
        var one = new RefundCommand(UUID.randomUUID(), c.getOrderRef(), paid.getTransactionRef(), c.getMoney(), "CANCELLED");
        var two = new RefundCommand(UUID.randomUUID(), c.getOrderRef(), paid.getTransactionRef(), c.getMoney(), "CANCELLED");
        var pool = Executors.newFixedThreadPool(2);
        try {
            var results = pool.invokeAll(List.of(() -> bank.refund(one).getStatus(), () -> bank.refund(two).getStatus()));
            assertEquals(1, results.stream().filter(f -> { try { return f.get() == OperationStatus.SUCCEEDED; } catch (Exception e) { throw new AssertionError(e); } }).count());
        } finally { pool.shutdownNow(); }
        assertEquals(0, new BigDecimal("100.00").compareTo(accounts.findById("customer").orElseThrow().getBalance()));
    }
    @Test void concurrentPaymentsCannotOverdraw() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        try {
            var a = payment("75.00"); var b = payment("75.00");
            var results = pool.invokeAll(List.of(() -> bank.transfer(a).getStatus(), () -> bank.transfer(b).getStatus()));
            assertEquals(1, results.stream().filter(f -> { try { return f.get() == OperationStatus.SUCCEEDED; } catch (Exception e) { throw new AssertionError(e); } }).count());
        } finally { pool.shutdownNow(); }
        assertEquals(0, new BigDecimal("25.00").compareTo(accounts.findById("customer").orElseThrow().getBalance()));
    }
    @Test void duplicateConcurrentPaymentReturnsOriginalTransaction() throws Exception {
        var c = payment("25.00"); var pool = Executors.newFixedThreadPool(2);
        try {
            var tasks = List.<Callable<String>>of(() -> bank.transfer(c).getTransactionRef(), () -> bank.transfer(c).getTransactionRef());
            var results = pool.invokeAll(tasks); assertEquals(results.get(0).get(), results.get(1).get());
        } finally { pool.shutdownNow(); }
        assertEquals(1, records.count());
    }
    @Test void rollbackDoesNotLeaveBalancesOrTransaction() {
        new TransactionTemplate(manager).executeWithoutResult(status -> { bank.transfer(payment("25.00")); status.setRollbackOnly(); });
        assertEquals(0, records.count()); assertEquals(0, new BigDecimal("100.00").compareTo(accounts.findById("customer").orElseThrow().getBalance()));
    }
}
