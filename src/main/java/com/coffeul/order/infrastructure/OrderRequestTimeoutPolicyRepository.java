package com.coffeul.order.infrastructure;

import com.coffeul.common.error.BusinessException;
import com.coffeul.order.application.OrderErrorCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class OrderRequestTimeoutPolicyRepository {
    private final JdbcTemplate jdbc;

    public OrderRequestTimeoutPolicyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 접수 트랜잭션에서 현재 정책을 읽고 기한이 저장될 때까지 정책 행을 공유 잠금한다. */
    @Transactional(propagation = Propagation.MANDATORY)
    public int timeoutSeconds() {
        return jdbc.query("""
                SELECT timeout_seconds FROM order_request_timeout_policy
                WHERE policy_key = 'ORDER_ACCEPTANCE'
                FOR SHARE
                """, (rs, row) -> rs.getInt(1)).stream()
                .filter(seconds -> seconds > 0).findFirst()
                .orElseThrow(() -> new BusinessException(OrderErrorCode.REQUEST_TIMEOUT_POLICY_NOT_READY));
    }
}
