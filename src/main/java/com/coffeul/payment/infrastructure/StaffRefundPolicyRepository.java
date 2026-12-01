package com.coffeul.payment.infrastructure;

import com.coffeul.common.error.BusinessException;
import com.coffeul.payment.api.PaymentErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class StaffRefundPolicyRepository {
    private final JdbcTemplate jdbc;

    public StaffRefundPolicyRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** 환경 변수·상수·캐시로 대신하지 않고 매번 현재 정책 행을 읽는다. */
    public int windowHours() {
        return jdbc.query("SELECT refund_window_hours FROM payment_refund_policy WHERE policy_key = 'STAFF_REFUND'",
                (rs, row) -> rs.getInt(1)).stream().filter(hours -> hours > 0).findFirst()
                .orElseThrow(() -> new BusinessException(PaymentErrorCode.REFUND_POLICY_NOT_READY));
    }
}
