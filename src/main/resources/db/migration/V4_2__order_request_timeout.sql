ALTER TABLE orders
    ADD COLUMN auto_canceled_at DATETIME(6) NULL COMMENT '접수 대기 시간 초과 자동 취소 시각 (UTC)' AFTER canceled_at,
    DROP CHECK ck_orders_status,
    ADD CONSTRAINT ck_orders_status CHECK (status IN (
        'PENDING_PAYMENT', 'REQUESTED', 'ACCEPTED', 'MAKING', 'READY',
        'COMPLETED', 'CANCELED', 'AUTO_CANCELED', 'REJECTED', 'EXPIRED'
    )),
    ADD CONSTRAINT ck_orders_auto_canceled CHECK (
        (status = 'AUTO_CANCELED' AND auto_canceled_at IS NOT NULL
            AND placed_at IS NOT NULL AND business_date IS NOT NULL AND pickup_no IS NOT NULL)
        OR (status <> 'AUTO_CANCELED' AND auto_canceled_at IS NULL)
    ),
    ADD INDEX idx_orders_status_placed (status, placed_at, id);
