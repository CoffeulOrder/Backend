CREATE TABLE fcm_order_notification (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    device_id BIGINT NOT NULL,
    kind VARCHAR(10) NOT NULL,
    reason VARCHAR(64) NULL,
    amount INT NULL,
    attempts INT NOT NULL DEFAULT 0,
    available_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    state VARCHAR(10) NOT NULL DEFAULT 'QUEUED',
    UNIQUE KEY uk_fcm_order_destination (order_id, device_id, kind),
    KEY idx_fcm_notification_due (state, available_at, id),
    CONSTRAINT fk_fcm_notification_order FOREIGN KEY (order_id) REFERENCES orders(id),
    CONSTRAINT fk_fcm_notification_device FOREIGN KEY (device_id) REFERENCES fcm_device(id),
    CONSTRAINT ck_fcm_notification_kind CHECK (kind IN ('READY', 'REJECTED', 'REFUNDED')),
    CONSTRAINT ck_fcm_notification_state CHECK (state IN ('QUEUED', 'SENT', 'DROPPED'))
);
