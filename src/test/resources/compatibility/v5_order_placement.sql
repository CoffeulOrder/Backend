-- 미반영 PR #21, 5a575f80a353e6ffcb9f0e5b2566e669962d80a9의 V5 원문.
-- 별도 테스트 catalog에서 V4.2 이후 적용해 자동취소 제약과 공존하는지 검증한다.
ALTER TABLE orders DROP CHECK ck_orders_placed,
ADD CONSTRAINT ck_orders_placed CHECK (
    status IN ('PENDING_PAYMENT', 'EXPIRED')
    OR (status = 'REJECTED' AND rejected_at IS NOT NULL AND reject_reason_code IS NOT NULL
        AND placed_at IS NULL AND business_date IS NULL AND pickup_no IS NULL)
    OR (placed_at IS NOT NULL AND business_date IS NOT NULL AND pickup_no IS NOT NULL)
);
