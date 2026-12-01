package edu.team.harbor.email.e02;
import edu.team.harbor.email.notification.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
class SenderTest {
    @Test void logFieldsCannotInjectControlLinesOrUnicodeFormatting() {
        assertEquals("a b c d e",SimulatedEmailSender.safe("a\nb\rc\td\u2028e",100));
        assertEquals("a b",SimulatedEmailSender.safe("a\u202Eb",100));assertEquals("abc",SimulatedEmailSender.safe("abcdef",3));
    }
    @Test void simulatedSenderRefusesAnActiveDatabaseTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {assertThrows(IllegalStateException.class,()->new SimulatedEmailSender().send(null));}
        finally {TransactionSynchronizationManager.setActualTransactionActive(false);}
    }
    @Test void faultsAreDisabledByDefaultAndRequireExplicitSafeConfiguration() {
        var id=UUID.randomUUID();var disabled=new EmailFaultInjector(false,EmailFaultInjector.Stage.BEFORE_SEND,"HALT","","","jdbc:postgresql://127.0.0.1:5433/harbor_email","127.0.0.1");
        assertDoesNotThrow(()->disabled.hit(EmailFaultInjector.Stage.BEFORE_SEND,id));
        assertThrows(IllegalArgumentException.class,()->new EmailFaultInjector(true,EmailFaultInjector.Stage.BEFORE_SEND,"HALT",id.toString(),"harbor_email","jdbc:postgresql://127.0.0.1:5433/harbor_email","127.0.0.1"));
        assertThrows(IllegalArgumentException.class,()->new EmailFaultInjector(true,EmailFaultInjector.Stage.BEFORE_SEND,"FAIL",id.toString(),"harbor_email_test","jdbc:postgresql://127.0.0.1:5433/harbor_email_test","0.0.0.0"));
    }
    @Test void injectedFailureIsTargetedAndOneShot() {
        var id=UUID.randomUUID();var faults=new EmailFaultInjector(true,EmailFaultInjector.Stage.AFTER_LOG,"FAIL",id.toString(),"harbor_email_test","jdbc:postgresql://127.0.0.1:5433/harbor_email_test","127.0.0.1");
        assertDoesNotThrow(()->faults.hit(EmailFaultInjector.Stage.AFTER_LOG,UUID.randomUUID()));
        assertThrows(EmailFaultInjector.InjectedFault.class,()->faults.hit(EmailFaultInjector.Stage.AFTER_LOG,id));
        assertDoesNotThrow(()->faults.hit(EmailFaultInjector.Stage.AFTER_LOG,id));
    }
}
