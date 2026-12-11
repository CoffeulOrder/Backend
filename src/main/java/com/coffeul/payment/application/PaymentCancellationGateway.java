package com.coffeul.payment.application;

import com.coffeul.common.error.BusinessException;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.infrastructure.PaymentCancellationRepository.Claim;
import com.coffeul.payment.infrastructure.PortOnePaymentClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public class PaymentCancellationGateway {
    private final Environment environment;
    private final ObjectProvider<PortOnePaymentClient> portOne;

    public PaymentCancellationGateway(Environment environment, ObjectProvider<PortOnePaymentClient> portOne) {
        this.environment = environment;
        this.portOne = portOne;
    }

    public String activeProvider() {
        String mode = environment.getProperty("coffeul.payment.gateway", "fake");
        if ("portone".equals(mode) && portOne.getIfAvailable() != null) {
            return "INICIS_V2";
        }
        if ("fake".equals(mode) && environment.acceptsProfiles(Profiles.of("dev & !prod & !production"))
                && environment.getProperty("coffeul.dev.payment-flow-enabled", Boolean.class, false)) {
            return "FAKE";
        }
        return null;
    }

    public boolean supports(String provider) {
        return provider != null && provider.equals(activeProvider());
    }

    public boolean cancel(Claim claim) {
        var payment = claim.payment();
        if (!supports(payment.provider())) {
            throw new BusinessException(PaymentErrorCode.SETUP_NOT_READY);
        }
        boolean staffRefund = "STAFF_REFUND".equals(claim.requestType());
        if (!staffRefund && !"ORDER_CANCEL".equals(claim.requestType())) {
            throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        }
        if (staffRefund) {
            Integer remaining = claim.expectedCancellableAmount();
            if (remaining == null || claim.amount() <= 0 || claim.amount() > remaining || remaining > payment.amount()) {
                throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
            }
            if (!"STAFF".equals(claim.requestedByType())) {
                throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
            }
        } else if (payment.amount() != claim.amount() || claim.amount() <= 0) {
            throw new BusinessException(PaymentErrorCode.AMOUNT_MISMATCH);
        }
        String requester = switch (claim.requestedByType()) {
            case "CUSTOMER" -> "CUSTOMER";
            case "STAFF", "SYSTEM" -> "ADMIN";
            case null, default -> throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        };
        if (claim.reason() == null || claim.reason().isBlank() || claim.reason().length() > 200) {
            throw new BusinessException(PaymentErrorCode.PAYMENT_CONTEXT_MISMATCH);
        }
        if ("FAKE".equals(payment.provider()) || payment.locallyApproved()) {
            return true;
        }
        if (staffRefund) {
            return portOne.getObject().cancelAmount(new PortOnePaymentClient.CancellationPayment(
                    payment.paymentId(), payment.transactionId(), payment.storeId(), payment.channelKey(),
                    payment.amount()), claim.idempotencyKey(), claim.amount(), claim.expectedCancellableAmount());
        }
        return portOne.getObject().cancelFullPayment(new PortOnePaymentClient.CancellationPayment(
                payment.paymentId(), payment.transactionId(), payment.storeId(), payment.channelKey(),
                payment.amount()), claim.idempotencyKey(), requester, claim.reason());
    }
}
