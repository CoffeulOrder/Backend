-- 미반영 V5(#21)보다 앞에서 적용되는 주문 수령방법 확장.
-- 배포 전 동시 작업의 버전 중복과 실제 적용 버전을 확인한다. 기존 주문은 미지정(NULL)을 보존한다.
ALTER TABLE `orders`
    ADD COLUMN `fulfillment_type` VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NULL
        COMMENT '수령방법: DINE_IN / TAKEOUT, NULL은 기존 앱/주문 미지정',
    ADD CONSTRAINT `ck_orders_fulfillment_type`
        CHECK (`fulfillment_type` IS NULL OR `fulfillment_type` IN ('DINE_IN', 'TAKEOUT'));
