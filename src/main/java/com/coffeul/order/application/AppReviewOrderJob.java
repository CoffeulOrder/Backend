package com.coffeul.order.application;

import com.coffeul.order.domain.Order;
import com.coffeul.order.domain.OrderStatusHistory;
import com.coffeul.order.infrastructure.OrderRepository;
import com.coffeul.order.infrastructure.OrderStatusHistoryRepository;
import com.coffeul.store.api.PickupHoldPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;

@Component
public class AppReviewOrderJob {
    private static final Logger log = LoggerFactory.getLogger(AppReviewOrderJob.class);
    private static final PageRequest BATCH = PageRequest.of(0, 100);
    private static final Set<String> ACTIVE = Set.of(Order.STATUS_REQUESTED, Order.STATUS_ACCEPTED,
            Order.STATUS_MAKING, Order.STATUS_READY);

    private final OrderRepository orders;
    private final OrderStatusHistoryRepository history;
    private final PickupHoldPolicy pickupHold;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final boolean enabled;
    private final TransactionTemplate stepTransaction;

    public AppReviewOrderJob(OrderRepository orders, OrderStatusHistoryRepository history, PickupHoldPolicy pickupHold,
                             ApplicationEventPublisher events, ObjectProvider<Clock> clocks,
                             PlatformTransactionManager transactions,
                             @Value("${coffeul.app-review.enabled:false}") boolean enabled) {
        this.orders = orders;
        this.history = history;
        this.pickupHold = pickupHold;
        this.events = events;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.enabled = enabled;
        this.stepTransaction = new TransactionTemplate(transactions);
        this.stepTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelayString = "${coffeul.app-review.interval-ms:1000}")
    public void advanceDueOrders() {
        if (enabled) advanceDueOrders(clock.instant());
    }

    void advanceDueOrders(Instant now) {
        Instant stepAt = now.truncatedTo(ChronoUnit.MICROS);
        Instant afterTime = null;
        Long afterId = null;
        for (int batch = 0; batch < 100; batch++) {
            var candidates = orders.findDueAppReviewOrders(stepAt, afterTime, afterId, BATCH);
            for (var candidate : candidates) {
                try {
                    stepTransaction.executeWithoutResult(transaction -> advance(candidate.getId(), stepAt));
                } catch (RuntimeException error) {
                    log.warn("APP_REVIEW_ORDER_STEP_DEFERRED orderId={}", candidate.getId());
                }
                afterTime = candidate.getAppReviewNextAt();
                afterId = candidate.getId();
            }
            if (candidates.size() < BATCH.getPageSize()) return;
        }
    }

    private void advance(Long orderId, Instant now) {
        var order = orders.findByIdForUpdate(orderId).orElse(null);
        if (order == null || !order.isAppReview() || order.getAppReviewNextAt() == null
                || order.getAppReviewNextAt().isAfter(now) || !ACTIVE.contains(order.getStatus())
                || order.isRequestTimeoutDue(now)) {
            return;
        }

        String previous = order.getStatus();
        switch (previous) {
            case Order.STATUS_REQUESTED -> order.accept(now);
            case Order.STATUS_ACCEPTED -> order.startMaking(now);
            case Order.STATUS_MAKING -> order.markReady(now,
                    pickupHold.cleanupAvailableAt(order.getStoreId(), order.getBusinessDate(), now));
            case Order.STATUS_READY -> order.complete(now);
            default -> throw new IllegalStateException("Unexpected app review order status");
        }
        order.scheduleAppReviewStep(now);
        history.save(OrderStatusHistory.transitioned(orderId, previous, order.getStatus(), "SYSTEM", null, null));
        if (Order.STATUS_READY.equals(order.getStatus())) OrderReadyEvents.publish(events, order);
    }
}
