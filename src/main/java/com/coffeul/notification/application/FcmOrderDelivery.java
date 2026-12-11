package com.coffeul.notification.application;

import com.coffeul.auth.api.CustomerSessionApi;
import com.coffeul.notification.infrastructure.FcmClient;
import com.coffeul.notification.infrastructure.FcmOrderNotificationRepository;
import com.coffeul.notification.infrastructure.FcmOrderNotificationRepository.Destination;
import com.coffeul.notification.infrastructure.FcmOrderNotificationRepository.Job;
import com.coffeul.notification.infrastructure.FcmOrderNotificationRepository.Kind;
import com.coffeul.order.api.OrderReadyEvent;
import com.coffeul.order.api.OrderRefundedEvent;
import com.coffeul.order.api.OrderRejectedEvent;
import com.coffeul.store.api.PickupHoldPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

@Component
public class FcmOrderDelivery {
    private static final Logger log = LoggerFactory.getLogger(FcmOrderDelivery.class);
    private static final int MAX_ATTEMPTS = 5;
    private static final DateTimeFormatter KST_TIME = DateTimeFormatter.ofPattern("HH:mm")
            .withZone(ZoneId.of("Asia/Seoul"));

    private final FcmOrderNotificationRepository notifications;
    private final FcmClient client;
    private final CustomerSessionApi sessions;
    private final TransactionTemplate transactions;

    public FcmOrderDelivery(FcmOrderNotificationRepository notifications, FcmClient client, CustomerSessionApi sessions,
                            TransactionTemplate transactions) {
        this.notifications = notifications;
        this.client = client;
        this.sessions = sessions;
        this.transactions = transactions;
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void enqueueReady(OrderReadyEvent event) {
        if (client.enabled()) notifications.enqueue(event.orderId(), event.memberId(), Kind.READY, null, null);
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void enqueueRejection(OrderRejectedEvent event) {
        if (client.enabled()) {
            notifications.enqueue(event.orderId(), event.memberId(), Kind.REJECTED, event.reason(), null);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void enqueueRefund(OrderRefundedEvent event) {
        if (client.enabled()) {
            notifications.enqueue(event.orderId(), event.memberId(), Kind.REFUNDED, null, event.amount());
        }
    }

    @Scheduled(fixedDelayString = "${coffeul.notification.fcm.interval-ms:1000}",
            initialDelayString = "${coffeul.notification.fcm.interval-ms:1000}", scheduler = "fcmScheduler")
    public void deliver() {
        if (!client.enabled()) return;
        List<Long> due = notifications.dueIds();
        if (due.isEmpty()) return;
        var sender = client.prepare();
        for (long id : due) {
            try {
                transactions.executeWithoutResult(status -> notifications.lockDue(id)
                        .ifPresent(job -> send(job, sender)));
            } catch (RuntimeException error) {
                log.warn("FCM_DELIVERY_DEFERRED notificationId={} errorType={}", id, error.getClass().getSimpleName());
            }
        }
    }

    private void send(Job job, FcmClient.Sender sender) {
        // Keep the device bound to this customer until FCM accepts or rejects the message.
        var destination = notifications.lockDestination(job).orElse(null);
        if (destination == null || !sessions.isActive(destination.memberId(), destination.sessionFamilyId())) {
            notifications.finish(job.id(), false);
            return;
        }
        boolean ready = job.kind() == Kind.READY;
        LocalDateTime deadline = ready ? pickupDeadline(destination) : null;
        if (ready && (!"READY".equals(destination.orderStatus()) || destination.pickupNumber() == null || deadline == null)) {
            notifications.finish(job.id(), false);
            return;
        }
        var expiresAt = deadline != null && deadline.isBefore(job.expiresAt()) ? deadline : job.expiresAt();
        long ttlSeconds = Math.min(Duration.between(destination.serverTime(), expiresAt).toSeconds(), ready ? 60 : 3600);
        if (ttlSeconds <= 0) {
            notifications.finish(job.id(), false);
            return;
        }
        switch (sender.send(destination.token(), payload(job, destination, deadline), ttlSeconds)) {
            case SENT -> notifications.finish(job.id(), true);
            case UNREGISTERED -> {
                notifications.deactivateDevice(job.deviceId());
                notifications.finish(job.id(), false);
            }
            case DROPPED -> notifications.finish(job.id(), false);
            case RETRY -> {
                if (job.attempts() + 1 < MAX_ATTEMPTS) {
                    notifications.defer(job);
                } else {
                    notifications.finish(job.id(), false);
                }
            }
        }
    }

    private LocalDateTime pickupDeadline(Destination destination) {
        if (destination.pickupDeadline() != null) return destination.pickupDeadline();
        return destination.readyAt() == null
                ? null : destination.readyAt().plusMinutes(PickupHoldPolicy.DEFAULT_MINUTES);
    }

    private Map<String, String> payload(Job job, Destination destination, LocalDateTime deadline) {
        String type = job.kind().name();
        String orderId = Long.toString(job.orderId());
        return switch (job.kind()) {
            case READY -> Map.of("type", type, "orderId", orderId, "storeName", destination.storeName(),
                    "pickupNumber", destination.pickupNumber().toString(),
                    "deadline", KST_TIME.format(deadline.toInstant(ZoneOffset.UTC)));
            case REJECTED -> {
                String reason = customerRejectionReason(job.reason());
                yield reason == null ? Map.of("type", type, "orderId", orderId)
                        : Map.of("type", type, "orderId", orderId, "reason", reason);
            }
            case REFUNDED -> Map.of("type", type, "orderId", orderId, "amount", job.amount().toString());
        };
    }

    private String customerRejectionReason(String reason) {
        return switch (reason) {
            case "SOLD_OUT" -> "메뉴가 품절됐어요";
            case "INGREDIENT_SHORTAGE" -> "재료가 소진됐어요";
            case "STORE_BUSY" -> "매장이 주문을 처리하기 어려워요";
            case "STORE_CLOSING" -> "매장 영업이 끝나가요";
            case null, default -> null;
        };
    }
}
