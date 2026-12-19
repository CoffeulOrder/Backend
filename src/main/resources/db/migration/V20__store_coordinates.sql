-- 매장 좌표(WGS84). 고객 앱이 직선거리와 도보 시간을 계산한다. 값이 없으면 앱은 거리를 표시하지 않는다.
ALTER TABLE `store`
  ADD COLUMN `latitude` DECIMAL(10,7) NULL COMMENT '위도' AFTER `location`,
  ADD COLUMN `longitude` DECIMAL(10,7) NULL COMMENT '경도' AFTER `latitude`,
  ADD CONSTRAINT `ck_store_coordinates` CHECK (
    (`latitude` IS NULL AND `longitude` IS NULL)
    OR (`latitude` IS NOT NULL AND `longitude` IS NOT NULL
        AND `latitude` BETWEEN -90 AND 90 AND `longitude` BETWEEN -180 AND 180));
