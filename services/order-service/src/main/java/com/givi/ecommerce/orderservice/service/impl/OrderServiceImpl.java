package com.givi.ecommerce.orderservice.service.impl;

import com.givi.ecommerce.orderservice.client.InventoryClient;
import com.givi.ecommerce.orderservice.client.ProductClient;
import com.givi.ecommerce.orderservice.common.Money;
import com.givi.ecommerce.orderservice.dto.CreateOrderItemRequest;
import com.givi.ecommerce.orderservice.dto.CreateOrderRequest;
import com.givi.ecommerce.orderservice.dto.OrderResponse;
import com.givi.ecommerce.orderservice.dto.ProductResponse;
import com.givi.ecommerce.orderservice.entity.Order;
import com.givi.ecommerce.orderservice.entity.OrderItem;
import com.givi.ecommerce.orderservice.enums.OrderStatus;
import com.givi.ecommerce.orderservice.exception.OrderNotFoundException;
import com.givi.ecommerce.orderservice.mapper.OrderMapper;
import com.givi.ecommerce.orderservice.repository.OrderRepository;
import com.givi.ecommerce.orderservice.service.OrderService;
import com.givi.ecommerce.orderservice.service.StockOperationJournal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Service
public class OrderServiceImpl implements OrderService {

    private static final Logger log =
            LoggerFactory.getLogger(OrderServiceImpl.class);

    private final OrderRepository orderRepository;
    private final OrderMapper orderMapper;
    private final InventoryClient inventoryClient;
    private final ProductClient productClient;
    private final TransactionTemplate transactionTemplate;
    private final StockOperationJournal stockJournal;
    private final com.givi.ecommerce.orderservice.service.OrderHistoryReader history;

    public OrderServiceImpl(
            OrderRepository orderRepository,
            OrderMapper orderMapper,
            InventoryClient inventoryClient,
            ProductClient productClient,
            PlatformTransactionManager transactionManager,
            StockOperationJournal stockJournal,
            com.givi.ecommerce.orderservice.service.OrderHistoryReader history
    ) {
        this.orderRepository = orderRepository;
        this.orderMapper = orderMapper;
        this.inventoryClient = inventoryClient;
        this.productClient = productClient;
        this.stockJournal = stockJournal;
        this.history = history;

        this.transactionTemplate =
                new TransactionTemplate(transactionManager);

        this.transactionTemplate.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
    }

    @Override
    public OrderResponse createOrder(
            Long userId,
            CreateOrderRequest request
    ) {
        String saga = java.util.UUID.randomUUID().toString();
        var operations = stockJournal.prepare(saga, request.getItems());
        return createPreparedOrder(userId,request,saga,operations);
    }

    public OrderResponse createPreparedOrder(Long userId,CreateOrderRequest request,String saga,
            List<StockOperationJournal.Operation> operations) {

        try {
            return createOrderWithReservations(
                            userId,
                            request,
                            operations, saga
            );
        } catch (RuntimeException orderFailure) {

            try {
                stockJournal.abandon(saga);
                stockJournal.compensate(saga);
            } catch (RuntimeException restorationFailure) {
                orderFailure.addSuppressed(restorationFailure);
                log.error("Stock recovery remains in durable journal for saga {}", saga, restorationFailure);
            }

            throw orderFailure;
        }
    }

    private OrderResponse createOrderWithReservations(
            Long userId,
            CreateOrderRequest request,
            List<StockOperationJournal.Operation> operations, String saga
    ) {
        Order order = new Order();
        order.setUserId(userId);
        order.setStatus(OrderStatus.CREATED);

        List<OrderItem> orderItems = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;
        String orderCurrency = null;

        int operationIndex = 0;
        for (CreateOrderItemRequest itemRequest : request.getItems()) {

            ProductResponse product =
                    productClient.getProductById(
                            itemRequest.getProductId()
                    );

            if (product.getStatus() == null
                    || !"ACTIVE".equalsIgnoreCase(product.getStatus())) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Product is not active: "
                                + itemRequest.getProductId()
                );
            }

            if (product.getPrice() == null
                    || product.getPrice().getAmount() == null
                    || product.getPrice().getCurrency() == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY,
                        "Product Service returned invalid price for product: "
                                + itemRequest.getProductId()
                );
            }

            BigDecimal productPrice = product.getPrice().getAmount();
            String productCurrency = product.getPrice()
                    .getCurrency()
                    .toUpperCase(Locale.ROOT);
            if(itemRequest.getPriceAmount()==null||productPrice.compareTo(itemRequest.getPriceAmount())!=0
                    ||itemRequest.getCurrency()==null||!productCurrency.equalsIgnoreCase(itemRequest.getCurrency()))
                throw new com.givi.ecommerce.orderservice.exception.CheckoutConflictException("PRICE_CHANGED","A product price changed; review the cart before starting a new checkout");

            if (orderCurrency == null) {
                orderCurrency = productCurrency;
            }

            if (!orderCurrency.equals(productCurrency)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "All order items must use the same currency"
                );
            }

            inventoryClient.reserveStock(
                    itemRequest.getProductId(),
                    itemRequest.getQuantity(),
                    operations.get(operationIndex++).id()
            );

            OrderItem orderItem = new OrderItem();
            orderItem.setOrder(order);
            orderItem.setProductId(itemRequest.getProductId());
            orderItem.setQuantity(itemRequest.getQuantity());
            orderItem.setPrice(
                    new Money(productPrice, productCurrency)
            );

            orderItems.add(orderItem);

            totalAmount = totalAmount.add(
                    productPrice.multiply(
                            BigDecimal.valueOf(itemRequest.getQuantity())
                    )
            );
        }

        if(totalAmount.compareTo(BigDecimal.TEN.pow(36))>=0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Order total exceeds the supported maximum");
        order.setItems(orderItems);
        order.setTotalAmount(
                new Money(totalAmount, orderCurrency)
        );

        return transactionTemplate.execute(status -> {
            Order savedOrder = orderRepository.save(order);
            stockJournal.complete(saga, savedOrder.getId(), operations.size());
            return orderMapper.toResponse(savedOrder);
        });
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse getOrderById(Long orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() ->
                        new OrderNotFoundException(orderId)
                );

        return orderMapper.toResponse(order);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> getOrdersByUser(Long userId) {
        return getOrdersByUser(userId,org.springframework.data.domain.PageRequest.of(0,100,
                org.springframework.data.domain.Sort.by("id"))).getContent();
    }

    @Override
    @Transactional(readOnly = true)
    public Page<OrderResponse> getOrdersByUser(
            Long userId,
            Pageable pageable
    ) {
        if (history.supports(pageable)) return history.read(userId, pageable);
        return orderRepository.findByUserId(userId, pageable)
                .map(orderMapper::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<OrderResponse> getAllOrders(Pageable pageable) {
        return orderRepository.findAll(pageable)
                .map(orderMapper::toResponse);
    }

}
