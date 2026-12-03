package com.givi.ecommerce.orderservice;

import com.givi.ecommerce.orderservice.client.*;
import com.givi.ecommerce.orderservice.dto.*;
import com.givi.ecommerce.orderservice.entity.Order;
import com.givi.ecommerce.orderservice.mapper.OrderMapper;
import com.givi.ecommerce.orderservice.repository.OrderRepository;
import com.givi.ecommerce.orderservice.service.StockOperationJournal;
import com.givi.ecommerce.orderservice.service.impl.OrderServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import java.math.BigDecimal;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StockWorkflowTests {
    private final OrderRepository repository=mock(OrderRepository.class);
    private final ProductClient products=mock(ProductClient.class);
    private final InventoryClient inventory=mock(InventoryClient.class);
    private final StockOperationJournal journal=mock(StockOperationJournal.class);
    private final OrderServiceImpl service=new OrderServiceImpl(repository,new OrderMapper(),inventory,products,new AbstractPlatformTransactionManager() {
        protected Object doGetTransaction(){return new Object();}
        protected void doBegin(Object tx,TransactionDefinition definition){}
        protected void doCommit(DefaultTransactionStatus status){}
        protected void doRollback(DefaultTransactionStatus status){}
    },journal,mock(com.givi.ecommerce.orderservice.service.OrderHistoryReader.class));
    private CreateOrderRequest request() {
        var item=new CreateOrderItemRequest();item.setProductId(1L);item.setQuantity(2);item.setPriceAmount(BigDecimal.TEN);item.setCurrency("USD");
        var request=new CreateOrderRequest();request.setItems(List.of(item));
        when(journal.prepare(anyString(),anyList())).thenReturn(List.of(new StockOperationJournal.Operation("operation",1L,2)));
        var product=new ProductResponse();product.setId(1L);product.setStatus("ACTIVE");
        var price=new ProductResponse.MoneyResponse();price.setAmount(BigDecimal.TEN);price.setCurrency("USD");product.setPrice(price);
        when(products.getProductById(1L)).thenAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();return product;});
        return request;
    }
    @Test void restCallsDoNotHoldSqlTransactionButOrderAndJournalCompleteTogether() {
        var request=request();
        when(inventory.reserveStock(eq(1L),eq(2),anyString())).thenAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();return null;});
        when(repository.save(any(Order.class))).thenAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();Order order=call.getArgument(0);order.setId(99L);return order;});
        doAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();return null;}).when(journal).complete(anyString(),eq(99L),eq(1));
        assertThat(service.createOrder(10L,request).getId()).isEqualTo(99L);
        verify(journal).complete(anyString(),eq(99L),eq(1));verify(journal,never()).abandon(anyString());
    }
    @Test void unknownReserveOutcomeSchedulesCompensationInsteadOfIgnoringTheAttempt() {
        var request=request();
        when(inventory.reserveStock(eq(1L),eq(2),anyString())).thenThrow(new IllegalStateException("response lost after remote commit"));
        assertThatThrownBy(()->service.createOrder(10L,request)).isInstanceOf(IllegalStateException.class);
        verify(journal).abandon(anyString());verify(journal).compensate(anyString());verifyNoInteractions(repository);
    }
    @Test void persistenceFailureAlsoCompensatesPreparedStockOperations() {
        var request=request();when(repository.save(any())).thenThrow(new IllegalStateException("database unavailable"));
        assertThatThrownBy(()->service.createOrder(10L,request)).isInstanceOf(IllegalStateException.class);
        verify(journal).abandon(anyString());verify(journal).compensate(anyString());
    }
    @Test void changedPriceIsRejectedBeforeAnyStockReservation(){
        var request=request();request.getItems().getFirst().setPriceAmount(BigDecimal.ONE);
        assertThatThrownBy(()->service.createOrder(10L,request)).isInstanceOfSatisfying(com.givi.ecommerce.orderservice.exception.CheckoutConflictException.class,e->assertThat(e.getState()).isEqualTo("PRICE_CHANGED"));
        verify(inventory,never()).reserveStock(anyLong(),anyInt(),anyString());verify(journal).abandon(anyString());verify(journal).compensate(anyString());
    }
}
