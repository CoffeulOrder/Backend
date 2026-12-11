CREATE TABLE apns_device (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    member_id BIGINT NOT NULL,
    environment VARCHAR(11) NOT NULL,
    token VARCHAR(200) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    registered_at DATETIME(6) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE KEY uk_apns_destination (environment, token),
    KEY idx_apns_member (member_id, active),
    CONSTRAINT fk_apns_device_member FOREIGN KEY (member_id) REFERENCES member(id),
    CONSTRAINT ck_apns_environment CHECK (environment IN ('SANDBOX', 'PRODUCTION'))
);

CREATE TABLE apns_ready_notification (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    device_id BIGINT NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    available_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    state VARCHAR(10) NOT NULL DEFAULT 'QUEUED',
    UNIQUE KEY uk_apns_ready_destination (order_id, device_id),
    KEY idx_apns_ready_due (state, available_at, id),
    CONSTRAINT fk_apns_ready_order FOREIGN KEY (order_id) REFERENCES orders(id),
    CONSTRAINT fk_apns_ready_device FOREIGN KEY (device_id) REFERENCES apns_device(id),
    CONSTRAINT ck_apns_ready_state CHECK (state IN ('QUEUED', 'SENT', 'DROPPED'))
);
