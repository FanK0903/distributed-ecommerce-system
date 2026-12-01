package edu.team.harbor.store.p05;

import edu.team.harbor.bootstrap.*;
import edu.team.harbor.contracts.*;
import edu.team.harbor.store.config.PayloadCodec;
import edu.team.harbor.store.order.model.*;
import edu.team.harbor.store.order.service.*;
import edu.team.harbor.store.order.service.port.*;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ControlAndSchemaTest {
    @Test void wrongConfirmationCannotExecuteDdl() throws Exception {
        var c=mock(Connection.class);when(c.getCatalog()).thenReturn("harbor_store");
        assertThrows(IllegalStateException.class,()->P05SchemaInitializer.initialize(c,"harbor_bank"));verify(c,never()).getMetaData();
    }
    @Test void completeSchemaIsIdempotentAndPartialSchemaIsRefused() throws Exception {
        var all=connection(new HashSet<>(P05SchemaInitializer.TABLES));P05SchemaInitializer.initialize(all,"harbor_store");verify(all,never()).createStatement();
        var partial=connection(Set.of("refund_record"));assertThrows(IllegalStateException.class,()->P05SchemaInitializer.initialize(partial,"harbor_store"));verify(partial,never()).createStatement();
    }
    private Connection connection(Set<String> tables)throws Exception{
        var c=mock(Connection.class);var m=mock(DatabaseMetaData.class);when(c.getCatalog()).thenReturn("harbor_store");when(c.getMetaData()).thenReturn(m);
        when(m.getTables(eq("harbor_store"),eq("public"),anyString(),any())).thenAnswer(inv->{var r=mock(ResultSet.class);String name=inv.getArgument(2);when(r.next()).thenReturn(name.equals("store_order")||name.equals("order_saga")||P03SchemaInitializer.TABLES.contains(name)||P04SchemaInitializer.TABLES.contains(name)||tables.contains(name));return r;});return c;
    }
    @Test void genericDeliveryStatusCannotProveAnAbortEffect() {
        var validator=new org.springframework.validation.beanvalidation.LocalValidatorFactoryBean();validator.afterPropertiesSet();
        try {
            var codec=new PayloadCodec(new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules(),validator);
            var delivery=mock(DeliveryPort.class);var executor=new OperationExecutor(mock(WarehousePort.class),mock(BankPort.class),delivery,codec);
            UUID op=UUID.randomUUID(),order=UUID.randomUUID(),request=UUID.randomUUID();var command=new DeliveryControlCommand(op,order,"CANCEL",List.of());
            var claim=new WorkflowTransactionService.Claim(op,order,OperationType.DELIVERY_ABORT,null,request,codec.json(command),UUID.randomUUID(),true);
            var receipt=new DeliveryReceipt(request,OperationStatus.SUCCEEDED,null,false,null,DeliveryStage.REJECTED,null);
            when(delivery.queryControl(request,op)).thenReturn(receipt);assertEquals(OperationState.MANUAL_REVIEW,executor.execute(claim).state());
            receipt.setControl(new DeliveryControlProof(op,"ABORT_IF_UNACCEPTED",true,false,false,false));assertEquals(OperationState.SUCCEEDED,executor.execute(claim).state());
            receipt.getControl().setOperationId(UUID.randomUUID());assertEquals(OperationState.MANUAL_REVIEW,executor.execute(claim).state());
            verify(delivery,never()).queryDelivery(any());
        } finally {validator.close();}
    }
}
