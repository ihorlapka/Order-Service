package com.electronics.store.order_service.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

@Component
public class OrderServiceMetrics {

    private final MeterRegistry meterRegistry;

    private final Counter ordersReserved;
    private final Counter ordersReservationFailed;
    private final Counter ordersShipped;
    private final Counter ordersDelivered;
    private final Counter ordersDeliveryFailed;
    private final Counter ordersPaid;
    private final Counter ordersPaymentStuck;
    private final Counter outboxEventsPublished;
    private final Counter outboxEventsFailed;
    private final Timer orderCreationTimer;
    private final Timer orderCancellationTimer;
    private final Timer orderModificationTimer;

    public OrderServiceMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;

        this.ordersReserved = Counter.builder("orders_reserved_total")
                .description("Total number of orders reserved")
                .register(meterRegistry);

        this.ordersReservationFailed = Counter.builder("orders_reservation_failed_total")
                .description("Total number of orders with reservation failed")
                .register(meterRegistry);

        this.ordersShipped = Counter.builder("orders_shipped_total")
                .description("Total number of orders shipped")
                .register(meterRegistry);

        this.ordersDelivered = Counter.builder("orders_delivered_total")
                .description("Total number of orders delivered")
                .register(meterRegistry);

        this.ordersDeliveryFailed = Counter.builder("orders_delivery_failed_total")
                .description("Total number of orders with delivery failed")
                .register(meterRegistry);

        this.ordersPaid = Counter.builder("orders_paid_total")
                .description("Total number of orders paid")
                .register(meterRegistry);

        this.ordersPaymentStuck = Counter.builder("orders_payment_stuck_total")
                .description("Total number of orders with payment stuck")
                .register(meterRegistry);

        this.outboxEventsPublished = Counter.builder("outbox_events_published_total")
                .description("Total number of outbox events published")
                .register(meterRegistry);

        this.outboxEventsFailed = Counter.builder("outbox_events_failed_total")
                .description("Total number of outbox events failed to publish")
                .register(meterRegistry);

        this.orderCreationTimer = Timer.builder("orders_creation_duration")
                .description("Time taken to create an order")
                .publishPercentileHistogram(true)
                .register(meterRegistry);

        this.orderCancellationTimer = Timer.builder("orders_cancellation_duration")
                .description("Time taken to cancel an order")
                .publishPercentileHistogram(true)
                .register(meterRegistry);

        this.orderModificationTimer = Timer.builder("orders_modification_duration")
                .description("Time taken to modify an order")
                .publishPercentileHistogram(true)
                .register(meterRegistry);
    }

    public void incrementOrdersReserved() {
        ordersReserved.increment();
    }

    public void incrementOrdersReservationFailed() {
        ordersReservationFailed.increment();
    }

    public void incrementOrdersShipped() {
        ordersShipped.increment();
    }

    public void incrementOrdersDelivered() {
        ordersDelivered.increment();
    }

    public void incrementOrdersDeliveryFailed() {
        ordersDeliveryFailed.increment();
    }

    public void incrementOrdersPaid() {
        ordersPaid.increment();
    }

    public void incrementOrdersPaymentStuck() {
        ordersPaymentStuck.increment();
    }

    public void incrementOutboxEventsPublished() {
        outboxEventsPublished.increment();
    }

    public void incrementOutboxEventsFailed() {
        outboxEventsFailed.increment();
    }

    public Timer.Sample startOrderCreationTimer() {
        return Timer.start(meterRegistry);
    }

    public void recordOrderCreationTimer(Timer.Sample sample) {
        sample.stop(orderCreationTimer);
    }

    public Timer.Sample startOrderCancellationTimer() {
        return Timer.start(meterRegistry);
    }

    public void recordOrderCancellationTimer(Timer.Sample sample) {
        sample.stop(orderCancellationTimer);
    }

    public Timer.Sample startOrderModificationTimer() {
        return Timer.start(meterRegistry);
    }

    public void recordOrderModificationTimer(Timer.Sample sample) {
        sample.stop(orderModificationTimer);
    }

}