package com.coffeul.order.presentation;

import com.coffeul.common.error.BusinessException;
import com.coffeul.common.error.CommonErrorCode;
import com.coffeul.order.api.OrderAheadCountChangedEvent;
import com.coffeul.order.application.OrderQueryService.AheadCountTarget;
import jakarta.annotation.PreDestroy;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
class OrderAheadEventStream {

    private static final Duration MAX_CONNECTION_TIME = Duration.ofMinutes(2);
    private static final Duration HEARTBEAT_INTERVAL = Duration.ofSeconds(15);
    private static final int MAX_CONNECTIONS = 256;
    private static final String CONNECTED = "connected";
    private static final String CHANGED = "ahead-count-changed";

    private final Map<Long, Set<Subscription>> subscriptions = new ConcurrentHashMap<>();
    private final Semaphore connectionSlots = new Semaphore(MAX_CONNECTIONS);
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();

    SseEmitter open(AheadCountTarget target, Instant tokenExpiresAt) {
        Instant now = Instant.now();
        if (!tokenExpiresAt.isAfter(now)) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED);
        }
        Instant connectionLimit = now.plus(MAX_CONNECTION_TIME);
        Instant endsAt = tokenExpiresAt.isBefore(connectionLimit) ? tokenExpiresAt : connectionLimit;
        var emitter = new SseEmitter(Math.max(1, Duration.between(now, endsAt).toMillis()));
        if (!target.waiting()) {
            try {
                sendEvent(emitter, CONNECTED);
                emitter.complete();
            } catch (IOException ex) {
                throw new IllegalStateException("주문 대기 스트림을 시작하지 못했어요.", ex);
            }
            return emitter;
        }

        if (!connectionSlots.tryAcquire()) {
            throw new BusinessException(CommonErrorCode.TOO_MANY_REQUESTS);
        }
        var subscription = new Subscription(target, emitter, endsAt);
        emitter.onCompletion(() -> remove(subscription));
        emitter.onTimeout(() -> {
            remove(subscription);
            emitter.complete();
        });
        emitter.onError(error -> remove(subscription));
        subscriptions.compute(target.storeId(), (storeId, existing) -> {
            var group = existing == null ? ConcurrentHashMap.<Subscription>newKeySet() : existing;
            group.add(subscription);
            return group;
        });
        try {
            workers.execute(() -> stream(subscription));
        } catch (RejectedExecutionException ex) {
            remove(subscription);
            throw new BusinessException(CommonErrorCode.INTERNAL_ERROR);
        }
        return emitter;
    }

    @TransactionalEventListener
    public void orderChanged(OrderAheadCountChangedEvent change) {
        var group = subscriptions.get(change.storeId());
        if (group == null) {
            return;
        }
        for (var subscription : group) {
            var target = subscription.target;
            boolean ownOrderLeft = target.orderId().equals(change.orderId());
            if (ownOrderLeft) {
                subscription.orderLeftQueue.set(true);
            }
            if (ownOrderLeft || target.placedAt().isAfter(change.placedAt())) {
                subscription.changes.offer(Boolean.TRUE);
            }
        }
    }

    private void stream(Subscription subscription) {
        try {
            if (subscription.remainingMillis() > 0) {
                sendEvent(subscription.emitter, CONNECTED);
            }
            long remaining;
            while (!subscription.closed.get() && (remaining = subscription.remainingMillis()) > 0) {
                long wait = Math.min(remaining, HEARTBEAT_INTERVAL.toMillis());
                boolean changed = subscription.changes.poll(wait, TimeUnit.MILLISECONDS) != null;
                if (subscription.closed.get() || subscription.remainingMillis() <= 0) {
                    break;
                }
                boolean ownOrderLeft = subscription.orderLeftQueue.get();
                if (changed || ownOrderLeft) {
                    sendEvent(subscription.emitter, CHANGED);
                } else {
                    subscription.emitter.send(SseEmitter.event().comment("keepalive"));
                }
                if (ownOrderLeft) {
                    break;
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (IOException | IllegalStateException ex) {
            // 끊어진 SSE 전송의 종료 처리는 서블릿 컨테이너가 맡는다.
            return;
        } finally {
            remove(subscription);
        }
        subscription.emitter.complete();
    }

    private void sendEvent(SseEmitter emitter, String eventName) throws IOException {
        emitter.send(SseEmitter.event().name(eventName).data(Map.of(), MediaType.APPLICATION_JSON));
    }

    private void remove(Subscription subscription) {
        if (!subscription.closed.compareAndSet(false, true)) {
            return;
        }
        subscriptions.computeIfPresent(subscription.target.storeId(), (storeId, group) -> {
            group.remove(subscription);
            return group.isEmpty() ? null : group;
        });
        connectionSlots.release();
        subscription.changes.offer(Boolean.TRUE);
    }

    @PreDestroy
    void stop() {
        workers.shutdownNow();
    }

    private static final class Subscription {
        private final AheadCountTarget target;
        private final SseEmitter emitter;
        private final Instant endsAt;
        // 상세 조회를 다시 하라는 신호이므로 밀린 알림은 하나로 합쳐도 최신 값을 읽는다.
        private final ArrayBlockingQueue<Boolean> changes = new ArrayBlockingQueue<>(1);
        private final AtomicBoolean orderLeftQueue = new AtomicBoolean();
        private final AtomicBoolean closed = new AtomicBoolean();

        private Subscription(AheadCountTarget target, SseEmitter emitter, Instant endsAt) {
            this.target = target;
            this.emitter = emitter;
            this.endsAt = endsAt;
        }

        private long remainingMillis() {
            return Duration.between(Instant.now(), endsAt).toMillis();
        }
    }
}
