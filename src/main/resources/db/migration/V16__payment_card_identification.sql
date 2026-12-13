-- PG가 끝 네 자리 없이 BIN만 주는 거래(예: KG이니시스 카드 직접 결제)도 영수증에서 카드를 구분할 수 있게 한다.
-- 전체 카드번호는 저장하지 않는다. BIN(앞 6~8자리)과 발급사 코드, 기존 끝 네 자리만 보관한다.
ALTER TABLE payment
    ADD COLUMN card_bin VARCHAR(8) NULL COMMENT 'PG가 제공한 카드 BIN(앞 6~8자리)',
    ADD COLUMN card_issuer VARCHAR(40) NULL COMMENT 'PG가 제공한 카드 발급사 코드',
    ADD CONSTRAINT ck_payment_card_bin CHECK (card_bin REGEXP '^[0-9]{6,8}$'),
    ADD CONSTRAINT ck_payment_card_issuer CHECK (card_issuer REGEXP '^[A-Z][A-Z0-9_]{0,39}$'),
    COMMENT = '결제 시도 1건 = 1행. 카드번호는 BIN과 마지막 네 자리만 저장한다.';
