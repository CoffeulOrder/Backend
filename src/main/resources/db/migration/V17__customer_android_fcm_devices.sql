CREATE TABLE fcm_device (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    member_id BIGINT NOT NULL,
    session_family_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    token VARCHAR(1024) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    registered_at DATETIME(6) NOT NULL,
    active BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE KEY uk_fcm_device_token (token),
    KEY idx_fcm_device_member (member_id, active, session_family_id),
    CONSTRAINT fk_fcm_device_member FOREIGN KEY (member_id) REFERENCES member(id)
);
