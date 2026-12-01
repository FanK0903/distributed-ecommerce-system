package edu.team.harbor.store.p04;

import edu.team.harbor.bootstrap.P04SchemaInitializer;
import edu.team.harbor.store.order.service.WarehouseAllocationService;
import org.junit.jupiter.api.Test;
import java.sql.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AllocationAndSchemaTest {
    final WarehouseAllocationService allocator=new WarehouseAllocationService();
    final UUID a=ProtocolFixture.A,b=ProtocolFixture.B;
    @Test void singleWarehouseWinsBeforeGreedyCombination() { assertEquals(Map.of(b,6),allocator.allocate(6,Map.of(a,4,b,7))); }
    @Test void combinationUsesStableOrderAndExactQuantity() { assertEquals(Map.of(a,4,b,5),allocator.allocate(9,Map.of(b,7,a,4))); }
    @Test void insufficientStockAndIntegerBoundaryAreHandled() { assertTrue(allocator.allocate(12,Map.of(a,4,b,7)).isEmpty()); assertEquals(Map.of(a,Integer.MAX_VALUE-1,b,1),allocator.allocate(Integer.MAX_VALUE,Map.of(a,Integer.MAX_VALUE-1,b,10))); }
    @Test void invalidQuantitiesAreRejected() { assertThrows(IllegalArgumentException.class,()->allocator.allocate(0,Map.of(a,4))); assertThrows(IllegalArgumentException.class,()->allocator.allocate(1,Map.of(a,-1))); }
    @Test void wrongSchemaConfirmationDoesNotReachDdl() throws Exception { var connection=mock(Connection.class);when(connection.getCatalog()).thenReturn("harbor_store"); assertThrows(IllegalStateException.class,()->P04SchemaInitializer.initialize(connection,"harbor_bank"));verify(connection,never()).getMetaData(); }
    @Test void fullSchemaIsIdempotentAndPartialSchemaIsRefused() throws Exception {
        var complete=connection(new HashSet<>(P04SchemaInitializer.TABLES)); P04SchemaInitializer.initialize(complete,"harbor_store");verify(complete,never()).createStatement();
        var partial=connection(Set.of("order_allocation"));assertThrows(IllegalStateException.class,()->P04SchemaInitializer.initialize(partial,"harbor_store"));verify(partial,never()).createStatement();
    }
    private Connection connection(Set<String> tables) throws Exception {
        var connection=mock(Connection.class);var metadata=mock(DatabaseMetaData.class);when(connection.getCatalog()).thenReturn("harbor_store");when(connection.getMetaData()).thenReturn(metadata);
        when(metadata.getTables(eq("harbor_store"),eq("public"),anyString(),any())).thenAnswer(invocation->{var result=mock(ResultSet.class);String name=invocation.getArgument(2);when(result.next()).thenReturn(name.equals("store_order")||name.equals("order_saga")||edu.team.harbor.bootstrap.P03SchemaInitializer.TABLES.contains(name)||tables.contains(name));return result;});return connection;
    }
}
