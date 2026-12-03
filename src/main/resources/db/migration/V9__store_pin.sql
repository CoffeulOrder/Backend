-- B12 매장 공용 PIN(2차 비밀번호). 매장마다 하나이고, 사장님과 그 매장에 배정된 직원이 같이 쓴다.
-- pin_version은 PIN을 바꿀 때마다 올라간다. 증명에 발급 당시 버전을 넣어, 바뀌기 전에 받은 증명을 폐기한다.
CREATE TABLE store_pin (
    store_id BIGINT NOT NULL PRIMARY KEY,
    pin_hash VARCHAR(100) NOT NULL COMMENT 'bcrypt',
    pin_version INT NOT NULL DEFAULT 1,
    updated_by BIGINT NOT NULL COMMENT '마지막으로 설정한 사장님 staff_account.id',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_store_pin_store FOREIGN KEY (store_id) REFERENCES store (id),
    CONSTRAINT fk_store_pin_updated_by FOREIGN KEY (updated_by) REFERENCES staff_account (id),
    CONSTRAINT ck_store_pin_version CHECK (pin_version > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
