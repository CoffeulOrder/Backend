package com.coffeul.payment.application;

import com.coffeul.common.error.BusinessException;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.infrastructure.PortOnePaymentClient;
import com.coffeul.payment.infrastructure.PortOnePaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
@ConditionalOnProperty(name = "coffeul.payment.gateway", havingValue = "portone")
public class PortOneReviewChannel {
    private static final Logger log = LoggerFactory.getLogger(PortOneReviewChannel.class);

    private final PortOnePaymentClient client;
    private final boolean enabled;
    private final String storeId;
    private final String channelKey;
    private final String proofPaymentId;
    private volatile Instant confirmedUntil = Instant.EPOCH;

    public PortOneReviewChannel(PortOnePaymentClient client,
            @Value("${coffeul.app-review.enabled:false}") boolean enabled,
            @Value("${coffeul.app-review.portone-store-id:}") String storeId,
            @Value("${coffeul.app-review.portone-channel-key:}") String channelKey,
            @Value("${coffeul.app-review.portone-proof-payment-id:}") String proofPaymentId) {
        this.client = client;
        this.enabled = enabled;
        this.storeId = storeId;
        this.channelKey = channelKey;
        this.proofPaymentId = proofPaymentId;
    }

    /** A read-only lookup checks actual PortOne channel metadata before any review checkout can open. */
    @Scheduled(fixedDelay = 60_000)
    public void checkChannel() {
        if (!enabled || storeId.isBlank() || channelKey.isBlank() || proofPaymentId.isBlank()) return;
        try {
            boolean confirmed = client.getCheckoutState(proofPaymentId, storeId)
                    .filter(payment -> proofPaymentId.equals(payment.paymentId()) && storeId.equals(payment.storeId())
                            && channelKey.equals(payment.channelKey()) && "TEST".equals(payment.channelType())
                            && "V2".equals(payment.version())
                            && PortOnePaymentRepository.PROVIDER.equals(payment.provider()))
                    .isPresent();
            confirmedUntil = confirmed ? Instant.now().plusSeconds(90) : Instant.EPOCH;
        } catch (RuntimeException error) {
            confirmedUntil = Instant.EPOCH;
            log.warn("APP_REVIEW_PORTONE_CHANNEL_UNVERIFIED");
        }
    }

    public void requireTestChannel(String checkoutStoreId, String checkoutChannelKey) {
        if (!confirmedUntil.isAfter(Instant.now()) || !storeId.equals(checkoutStoreId)
                || !channelKey.equals(checkoutChannelKey)) {
            throw new BusinessException(PaymentErrorCode.SETUP_NOT_READY);
        }
    }
}
