package com.coffeul.order.application;

import com.coffeul.order.domain.Order;
import com.coffeul.order.infrastructure.OrderRepository;
import com.coffeul.order.infrastructure.OrderRepository.RequestTimeoutCandidate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** 3분 경과부터 주기적으로 처리한다. 건별 실패는 다음 주기에 재시도하며 나머지 주문을 막지 않는다. */
@Component
public class OrderRequestTimeoutJob {

    private static final Logger log = LoggerFactory.getLogger(OrderRequestTimeoutJob.class);

    private final OrderRepository orders;
    private final OrderRequestTimeoutService timeouts;
    private final Clock clock;
    private final boolean enabled;
    private final int batchSize;
    private final int maxBatches;

    public OrderRequestTimeoutJob(OrderRepository orders, OrderRequestTimeoutService timeouts,
            ObjectProvider<Clock> clocks,
            @Value("${coffeul.order.request-timeout.enabled:true}") boolean enabled,
            @Value("${coffeul.order.request-timeout.batch-size:100}") int batchSize,
            @Value("${coffeul.order.request-timeout.max-batches:100}") int maxBatches) {
        this.orders = orders;
        this.timeouts = timeouts;
        this.clock = clocks.getIfAvailable(Clock::systemUTC);
        this.enabled = enabled;
        this.batchSize = Math.clamp(batchSize, 1, 1000);
        this.maxBatches = Math.clamp(maxBatches, 1, 1000);
    }

    @Scheduled(fixedDelayString = "${coffeul.order.request-timeout.interval-ms:10000}",
            initialDelayString = "${coffeul.order.request-timeout.initial-delay-ms:10000}")
    public void scheduledRun() {
        if (enabled) {
            cancelOverdue(clock.instant());
        }
    }

    public int cancelOverdue(Instant now) {
        Objects.requireNonNull(now, "now");
        Instant threshold = now.minus(Order.REQUEST_TIMEOUT);
        Instant afterPlacedAt = null;
        Long afterId = null;
        int canceled = 0;
        for (int batch = 0; batch < maxBatches; batch++) {
            List<RequestTimeoutCandidate> candidates = orders.findRequestTimeoutCandidates(
                    threshold, afterPlacedAt, afterId, PageRequest.of(0, batchSize));
            if (candidates.isEmpty()) {
                return canceled;
            }
            for (RequestTimeoutCandidate candidate : candidates) {
                try {
                    if (timeouts.cancelIfOverdue(candidate.getId(), now)) {
                        canceled++;
                    }
                } catch (RuntimeException error) {
                    // 예외 원문에는 결제 응답 등이 섞일 수 있어 식별자와 고정 문구만 기록한다.
                    log.warn("ORDER_REQUEST_TIMEOUT_DEFERRED orderId={}", candidate.getId());
                }
                afterPlacedAt = candidate.getPlacedAt();
                afterId = candidate.getId();
            }
            if (candidates.size() < batchSize) {
                return canceled;
            }
        }
        log.warn("ORDER_REQUEST_TIMEOUT_BATCH_LIMIT canceled={}", canceled);
        return canceled;
    }
}
