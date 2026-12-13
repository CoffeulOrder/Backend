package com.coffeul.payment;

import com.coffeul.common.error.BusinessException;
import com.coffeul.payment.api.PaymentErrorCode;
import com.coffeul.payment.api.PortOneMerchantConfigPort;
import com.coffeul.payment.api.PortOnePaymentApi;
import com.coffeul.payment.application.PortOnePaymentPreparationService;
import com.coffeul.payment.infrastructure.PortOnePaymentRepository;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AppReviewLocalApprovalTest {

    /** 로컬 승인이 저장되지 않았는데 주문이 접수되면 안 된다. */
    @Test
    void failsWhenTheLocalApprovalWasNotStored() {
        var configs = mock(PortOneMerchantConfigPort.class);
        var repository = mock(PortOnePaymentRepository.class);
        when(configs.findActiveConfig(5L))
                .thenReturn(Optional.of(new PortOneMerchantConfigPort.Config(1L, null, null, true)));
        when(repository.find(7L, "ORDER-1")).thenReturn(Optional.of(new PortOnePaymentApi.Attempt(
                9L, 7L, "ORDER-1", "READY", 4500, null, null, null, null, true)));
        when(repository.approve(anyLong(), any())).thenReturn(0);
        var service = new PortOnePaymentPreparationService(configs, repository);

        assertThatThrownBy(() -> service.prepareFirstAttempt(7L, 5L, "ORDER", 4500))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> org.assertj.core.api.Assertions.assertThat(error.errorCode())
                                .isEqualTo(PaymentErrorCode.INVALID_STATE));
    }
}
