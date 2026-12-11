ALTER TABLE payment
    ADD COLUMN card_last_four CHAR(4) NULL COMMENT '영수증 표시용 카드번호 마지막 네 자리',
    ADD COLUMN installment_months SMALLINT UNSIGNED NULL COMMENT 'PG가 제공한 할부 개월 수',
    ADD COLUMN approval_number VARCHAR(64) NULL COMMENT '카드 승인번호',
    ADD COLUMN easy_pay_provider VARCHAR(40) NULL COMMENT 'PG가 제공한 간편결제사 코드',
    ADD CONSTRAINT ck_payment_card_last_four CHECK (card_last_four REGEXP '^[0-9]{4}$'),
    ADD CONSTRAINT ck_payment_installment_months CHECK (installment_months BETWEEN 0 AND 99),
    COMMENT = '결제 시도 1건 = 1행. 카드번호는 마지막 네 자리만 저장한다.';
