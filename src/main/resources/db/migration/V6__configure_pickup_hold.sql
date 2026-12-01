ALTER TABLE `store`
  ADD COLUMN `pickup_hold_minutes` INT NOT NULL DEFAULT 20,
  ADD CONSTRAINT `ck_store_pickup_hold_minimum` CHECK (`pickup_hold_minutes` >= 5);

ALTER TABLE `store_business_hour`
  ADD COLUMN `last_order_time` TIME NULL,
  ADD CONSTRAINT `ck_store_business_hour_last_order` CHECK (
    `last_order_time` IS NULL OR (NOT `is_closed` AND `last_order_time` >= `open_time` AND `last_order_time` < `close_time`)
  );

ALTER TABLE `orders`
  ADD COLUMN `cleanup_available_at` DATETIME(6) NULL;
