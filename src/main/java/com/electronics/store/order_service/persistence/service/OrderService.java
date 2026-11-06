package com.electronics.store.order_service.persistence.service;

import com.electronics.store.order_service.controllers.dto.RequestItem;
import com.electronics.store.order_service.controllers.misc.CreateOrderRequest;
import com.electronics.store.order_service.controllers.misc.UpdateOrderRequest;
import com.electronics.store.order_service.metrics.OrderServiceMetrics;
import com.electronics.store.order_service.persistence.enums.OrderStatus;
import com.electronics.store.order_service.persistence.model.Order;
import com.electronics.store.order_service.persistence.model.OutboxEvent;
import com.electronics.store.order_service.persistence.model.OrderItem;
import com.electronics.store.order_service.persistence.repositories.OrderRepository;
import com.electronics.store.order_service.persistence.service.exceptions.*;
import com.electronics.store.order_service.processor.Saga;
import com.electronics.store.order_service.rabbit.message.InventoryFailedData;
import com.electronics.store.order_service.rabbit.message.InventoryReservedData;
import com.electronics.store.order_service.rabbit.message.ReservedItem;
import com.electronics.store.outbox_event_publisher.PublishmentTriggerEvent;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.CollectionUtils;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;

import static io.micrometer.core.instrument.Timer.Sample;
import static com.electronics.store.order_service.persistence.enums.OrderStatus.*;
import static com.electronics.store.order_service.persistence.enums.PublishmentStatus.*;
import static com.electronics.store.order_service.persistence.enums.EventType.*;
import static com.electronics.store.order_service.persistence.mapping.EntityCreator.*;
import static java.util.stream.Collectors.toMap;
import static java.util.stream.Collectors.toSet;

@Slf4j
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final OutboxEventService outboxEventService;
    private final ApplicationEventPublisher eventPublisher;
    private final OrderServiceMetrics metrics;

    public Optional<Order> findByOrderWithItemsById(UUID orderId) {
        return orderRepository.findOrderWithItemsById(orderId);
    }

    @Saga(ORDER_CREATED)
    @Transactional
    public Order persist(@Valid CreateOrderRequest request) {
        final Sample orderCreationTimer = metrics.startOrderCreationTimer();
        try {
            final Order order = orderRepository.save(createOrder(request));
            outboxEventService.persist(createOutboxEventForNewOrder(order));
            publishTriggerEvent(new PublishmentTriggerEvent(order.getId()));
            log.info("Order stored orderId: {}", order.getId());
            return order;
        } finally {
            metrics.recordOrderCreationTimer(orderCreationTimer);
        }
    }

    @Saga(ORDER_CANCELLED)
    @Transactional
    public void cancelOrder(UUID orderId) {
        final Sample orderCancellationTimer = metrics.startOrderCancellationTimer();
        try {
            final OutboxEvent outboxEvent = outboxEventService.findLastByOrderIdForUpdate(orderId)
                    .orElseThrow(() -> new OutboxEventNotFoundException("Outbox event with orderId: " + orderId + " not found!"));
            log.info("Found the latest outbox event: {}", outboxEvent);
            if (NEW.equals(outboxEvent.getStatus()) && ORDER_CREATED.equals(outboxEvent.getEventType())) {
                int orderRows = orderRepository.removeById(orderId);
                int outboxEventRows = outboxEventService.removeByOrderId(orderId);
                if (orderRows != 1 || outboxEventRows != 1) {
                    log.error("Expected to be removed only one Order and one OutboxEvent but there were removed " +
                            "orders: {}, outboxEvents: {}", orderRows, outboxEventRows);
                }
                log.info("Outbox event with orderId: {} is cancelled", orderId);
                return;
            } else if (ORDER_CANCELLED.equals(outboxEvent.getEventType())) {
                log.info("Outbox event cancelling with orderId: {} has already been triggered", orderId);
                throw new OrderIsAlreadyCancelledException("Outbox event with orderId: " + orderId + " is cancelled");
            } else if (SHIPMENT_CREATED.equals(outboxEvent.getEventType()) || SHIPMENT_COMPLETED.equals(outboxEvent.getEventType())) {
                log.info("Unable to cancel outbox event with orderId: {}, because shipment has already been started", orderId);
                throw new OrderCancellationIsNotAllowedException("Unable to cancel outbox event with orderId: " + orderId +
                        " because shipment has already been started");
            }
            final Order order = orderRepository.findById(orderId).orElseThrow(() -> new OrderNotFoundException("Order with orderId: " + orderId + " not found!"));
            order.setStatus(CANCELLED);
            outboxEventService.persist(createOutboxEventForCancelledOrder(order));
            publishTriggerEvent(new PublishmentTriggerEvent(orderId));
            log.info("Order orderId: {} is being cancelled", orderId);
        } finally {
            metrics.recordOrderCancellationTimer(orderCancellationTimer);
        }
    }

    public List<Order> findByCustomerId(UUID customerId) {
        return orderRepository.findOrdersByCustomerId(customerId);
    }

    @Saga(ORDER_MODIFIED)
    @Transactional
    public Order patch(@Valid UpdateOrderRequest request) {
        final Sample orderModificationTimer = metrics.startOrderModificationTimer();
        try {
            final Set<RequestItem> newItems = request.itemsToUpdate();
            if (CollectionUtils.isEmpty(newItems)) {
                throw new UpdateRequestIsNotValidException("Items to update should be present, orderId: " + request.orderId() + "!");
            }
            final Order order = orderRepository.findOrderWithItemsByIdForUpdate(request.orderId())
                    .orElseThrow(() -> new OrderNotFoundException("Order with orderId: " + request.orderId() + " not found!"));
            if (CANCELLED.equals(order.getStatus())) {
                throw new OrderIsAlreadyCancelledException("Order: " + request.orderId() + " has already been cancelled");
            } else if (canNotBeModified(order.getStatus())) {
                throw new OrderChangeRestrictedException("Order: " + request.orderId() + " cannot be modified anymore!");
            }
            order.getItems().removeIf(existingItem -> {
                boolean noSuchItem = noSuchItem(newItems, existingItem.getItemId());
                if (noSuchItem) {
                    existingItem.setOrder(null);
                }
                return noSuchItem;
            });
            final Map<UUID, OrderItem> orderItemsByIds = order.getItems().stream()
                    .collect(toMap(OrderItem::getItemId, Function.identity()));
            for (RequestItem requestItem : newItems) {
                orderItemsByIds.compute(requestItem.itemId(), (k, v) -> {
                    if (v == null) {
                        final OrderItem orderItem = new OrderItem(requestItem.itemId(), requestItem.quantity(), order);
                        order.getItems().add(orderItem);
                        return orderItem;
                    } else {
                        v.setQuantity(requestItem.quantity());
                        return v;
                    }
                });
            }
            log.info("Items were updated successfully: {}, requestId: {}", newItems, request.requestId());
            order.setStatus(MODIFIED);
            outboxEventService.persist(createOutboxEvent(order, order.getItems(), ORDER_MODIFIED, NEW));
            publishTriggerEvent(new PublishmentTriggerEvent(request.orderId()));
            log.info("Order patched: {}", order);
            return order;
        } finally {
            metrics.recordOrderModificationTimer(orderModificationTimer);
        }
    }

    @Saga(INVENTORY_RESERVED)
    @Transactional
    public void updateReserved(UUID orderId, InventoryReservedData inventoryReserved) {
        log.info("Processing inventory reserved orderId: {}", orderId);
        final Order order = orderRepository.findOrderWithItemsByIdForUpdate(orderId)
                .orElseThrow(() -> new OrderNotFoundException("Order with orderId: " + orderId + " not found!"));
        order.setStatus(RESERVED);
        order.setTotalPrice(calculateTotalPrice(inventoryReserved));
        final Map<UUID, ReservedItem> reservedItemByItemId = inventoryReserved.reservedItems().stream()
                .collect(toMap(ReservedItem::itemId, Function.identity()));
        order.getItems().forEach(item -> {
            final ReservedItem reservedItem = reservedItemByItemId.get(item.getItemId());
            if (reservedItem == null) {
                throw new RuntimeException("Reserved Item with id " + item.getItemId() + " not found!");
            }
            item.setPrice(reservedItem.price());
            item.setItemUrl(reservedItem.itemUrl());
            item.setDescription(reservedItem.description());
        });
        log.info("Order updated with reserved items: {} {}", orderId, reservedItemByItemId);
        metrics.incrementOrdersReserved();
    }

    @Saga(INVENTORY_FAILED)
    @Transactional
    public void updateReservationFailed(UUID orderId, InventoryFailedData inventoryFailedData) {
        log.info("Processing inventory reservation failed, orderId: {}", orderId);
        orderRepository.updateStatus(orderId, RESERVATION_FAILED);
        log.info("Order updated with reservation failed, orderId: {} {}", orderId, inventoryFailedData);
        metrics.incrementOrdersReservationFailed();
    }

    private boolean canNotBeModified(OrderStatus status) {
        return SHIPPED.equals(status) || DELIVERED.equals(status) || DELIVERY_FAILED.equals(status)
                || PAYMENT_STUCK.equals(status) || PAID.equals(status);
    }

    private void publishTriggerEvent(PublishmentTriggerEvent applicationEvent) {
        log.info("Sending application event: {}", applicationEvent);
        eventPublisher.publishEvent(applicationEvent);
    }

    private BigDecimal calculateTotalPrice(InventoryReservedData inventoryReserved) {
        return inventoryReserved.reservedItems().stream()
                .map(ReservedItem::price)
                .reduce(BigDecimal::add)
                .orElseThrow(() -> new RuntimeException("Price not found"));
    }

    private boolean noSuchItem(Set<RequestItem> items, UUID itemIdToCheck) {
        return items.stream()
                .map(RequestItem::itemId)
                .noneMatch(itemIdToCheck::equals);
    }

    private Set<UUID> getItemIds(Order order) {
        return order.getItems().stream()
                .map(OrderItem::getItemId)
                .collect(toSet());
    }
}
