ALTER TABLE orders
    ADD COLUMN unclaimed_at DATETIME(6) NULL COMMENT '직원 미수령 정리 시각 (UTC)',
    ADD COLUMN partially_refunded_at DATETIME(6) NULL COMMENT '최근 부분 환불 성공 시각 (UTC)',
    ADD COLUMN refunded_at DATETIME(6) NULL COMMENT '누적 전액 환불 성공 시각 (UTC)',
    DROP CHECK ck_orders_status,
    ADD CONSTRAINT ck_orders_status CHECK (status IN (
        'PENDING_PAYMENT', 'REQUESTED', 'ACCEPTED', 'MAKING', 'READY', 'COMPLETED',
        'CANCELED', 'AUTO_CANCELED', 'REJECTED', 'EXPIRED', 'UNCLAIMED', 'PARTIALLY_REFUNDED', 'REFUNDED'
    )),
    ADD CONSTRAINT ck_orders_unclaimed CHECK (status <> 'UNCLAIMED' OR unclaimed_at IS NOT NULL),
    ADD CONSTRAINT ck_orders_staff_refund CHECK (
        (status <> 'PARTIALLY_REFUNDED' OR partially_refunded_at IS NOT NULL)
        AND (status <> 'REFUNDED' OR refunded_at IS NOT NULL)
    );

CREATE TABLE payment_refund_policy (
    policy_key VARCHAR(50) NOT NULL PRIMARY KEY,
    refund_window_hours INT NOT NULL,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT ck_payment_refund_policy_hours CHECK (refund_window_hours > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO payment_refund_policy (policy_key, refund_window_hours) VALUES ('STAFF_REFUND', 72);

ALTER TABLE payment_cancel
    ADD COLUMN request_type VARCHAR(20) NOT NULL DEFAULT 'ORDER_CANCEL',
    ADD COLUMN client_idempotency_key VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN requested_by_id BIGINT NULL,
    ADD COLUMN customer_memo VARCHAR(200) NULL,
    ADD COLUMN policy_hours_snapshot INT NULL,
    ADD COLUMN pg_remaining_amount INT NULL,
    ADD UNIQUE KEY uk_payment_cancel_client (payment_id, client_idempotency_key),
    ADD CONSTRAINT ck_payment_cancel_type CHECK (request_type IN ('ORDER_CANCEL', 'STAFF_REFUND')),
    ADD CONSTRAINT ck_payment_cancel_staff_refund CHECK (
        request_type <> 'STAFF_REFUND' OR (
            requested_by_type = 'STAFF' AND requested_by_id IS NOT NULL
            AND client_idempotency_key IS NOT NULL AND policy_hours_snapshot IS NOT NULL AND policy_hours_snapshot > 0
            AND pg_remaining_amount IS NOT NULL AND pg_remaining_amount >= cancel_amount
        )
    );
