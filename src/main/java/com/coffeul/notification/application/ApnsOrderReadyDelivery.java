package com.coffeul.notification.application;

import com.coffeul.notification.infrastructure.ApnsClient;
import com.coffeul.notification.infrastructure.ApnsNotificationRepository;
import com.coffeul.order.api.OrderReadyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@ConditionalOnProperty(name = "coffeul.notification.apns.enabled", havingValue = "true")
public class ApnsOrderReadyDelivery {
    private static final Logger log = LoggerFactory.getLogger(ApnsOrderReadyDelivery.class);
    private final ApnsNotificationRepository notifications;
    private final ApnsClient client;
    private final String environment;

    public ApnsOrderReadyDelivery(ApnsNotificationRepository notifications, ApnsClient client,
            @Value("${coffeul.notification.apns.environment:PRODUCTION}") String environment) {
        if (!"SANDBOX".equals(environment) && !"PRODUCTION".equals(environment)) {
            throw new IllegalStateException("APNs environment must be SANDBOX or PRODUCTION");
        }
        this.notifications = notifications;
        this.client = client;
        this.environment = environment;
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void enqueue(OrderReadyEvent event) {
        notifications.enqueueReady(event.orderId(), event.memberId(), environment);
    }

    @Scheduled(fixedDelayString = "${coffeul.notification.apns.interval-ms:1000}",
            initialDelayString = "${coffeul.notification.apns.interval-ms:1000}", scheduler = "apnsScheduler")
    public void deliver() {
        for (long id : notifications.dueIds()) {
            try {
                if (notifications.claim(id)) send(id);
            } catch (RuntimeException error) {
                log.warn("APNS_DELIVERY_DEFERRED notificationId={}", id);
            }
        }
    }

    private void send(long id) {
        var destination = notifications.destination(id).orElse(null);
        if (destination == null) {
            notifications.dropUnavailable(id);
            return;
        }
        switch (client.sendReady(destination)) {
            case SENT -> notifications.finish(id, destination.attempt(), true);
            case UNREGISTERED -> {
                notifications.deactivateUnregistered(destination);
                notifications.finish(id, destination.attempt(), false);
            }
            case DROPPED -> notifications.finish(id, destination.attempt(), false);
            case RETRY -> {
                if (destination.attempt() >= 5) notifications.finish(id, destination.attempt(), false);
            }
        }
    }
}
