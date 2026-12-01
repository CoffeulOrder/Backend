CREATE TABLE order_request_timeout_policy (
    policy_key VARCHAR(50) NOT NULL PRIMARY KEY,
    timeout_seconds INT NOT NULL,
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    CONSTRAINT ck_order_request_timeout_seconds CHECK (timeout_seconds > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO order_request_timeout_policy (policy_key, timeout_seconds) VALUES ('ORDER_ACCEPTANCE', 180);

ALTER TABLE orders
    ADD COLUMN request_deadline_at DATETIME(6) NULL COMMENT '접수 대기 기한 스냅샷 (UTC)' AFTER placed_at;

UPDATE orders o
JOIN order_request_timeout_policy p ON p.policy_key = 'ORDER_ACCEPTANCE'
SET o.request_deadline_at = TIMESTAMPADD(SECOND, p.timeout_seconds, o.placed_at),
    o.updated_at = o.updated_at
WHERE o.status = 'REQUESTED';

ALTER TABLE orders
    ADD CONSTRAINT ck_orders_request_deadline CHECK (
        (status <> 'REQUESTED' OR request_deadline_at IS NOT NULL)
        AND (request_deadline_at IS NULL OR (placed_at IS NOT NULL AND request_deadline_at > placed_at))
    ),
    ADD INDEX idx_orders_status_request_deadline (status, request_deadline_at, id);
