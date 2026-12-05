-- Set the four session variables to reviewed, environment-specific IDs before running.
-- This script expects two distinct, already verified school accounts created for App Review.
DELIMITER $$
CREATE PROCEDURE provision_app_review_catalog()
BEGIN
    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        RESIGNAL;
    END;

    START TRANSACTION;
    IF @reviewSchoolId IS NULL OR @reviewMerchantId IS NULL OR @reviewMemberOneId IS NULL
        OR @reviewMemberTwoId IS NULL OR @reviewMemberOneId = @reviewMemberTwoId THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Provide one school, one review merchant and two distinct review member IDs';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM merchant WHERE id = @reviewMerchantId AND status = 'ACTIVE' AND commission_rate = 0)
        OR EXISTS (SELECT 1 FROM store WHERE merchant_id = @reviewMerchantId AND app_review = FALSE)
        OR EXISTS (SELECT 1 FROM staff_account WHERE merchant_id = @reviewMerchantId)
        OR EXISTS (SELECT 1 FROM settlement WHERE merchant_id = @reviewMerchantId) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'The review merchant must be dedicated and have no normal stores, staff or settlements';
    END IF;

    IF (SELECT COUNT(*) FROM member WHERE id IN (@reviewMemberOneId, @reviewMemberTwoId)
            AND school_id = @reviewSchoolId AND status = 'ACTIVE' AND student_verified_at IS NOT NULL) <> 2
        OR EXISTS (SELECT 1 FROM orders WHERE member_id IN (@reviewMemberOneId, @reviewMemberTwoId) AND app_review = FALSE) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Use two active verified accounts belonging to the review school with no regular orders';
    END IF;

    IF EXISTS (SELECT 1 FROM store WHERE app_review = TRUE AND school_id = @reviewSchoolId
                AND (merchant_id <> @reviewMerchantId OR name NOT IN ('Test Cafe', '범석관 커플', '뉴밀레니엄센터 커플'))) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Review stores already exist outside the requested catalog';
    END IF;

    UPDATE member SET app_review = TRUE WHERE id IN (@reviewMemberOneId, @reviewMemberTwoId);

    -- 심사 결제는 PG를 호출하지 않는다. payment.merchant_pg_id FK를 채우는 내부 설정이며 PG 값과 비밀키가 없다.
    INSERT INTO merchant_pg (merchant_id, pg_provider, secret_ref)
    SELECT @reviewMerchantId, 'APP_REVIEW', 'none' FROM DUAL
    WHERE NOT EXISTS (SELECT 1 FROM merchant_pg WHERE merchant_id = @reviewMerchantId AND pg_provider = 'APP_REVIEW');

    INSERT INTO store (merchant_id, school_id, name, location, status, notice, app_review)
    SELECT @reviewMerchantId, @reviewSchoolId, requested.name, '심사용 매장', 'OPEN', '앱 심사 전용 매장입니다.', TRUE
    FROM (SELECT 'Test Cafe' AS name UNION ALL SELECT '범석관 커플' UNION ALL SELECT '뉴밀레니엄센터 커플') requested
    WHERE NOT EXISTS (SELECT 1 FROM store s WHERE s.school_id = @reviewSchoolId AND s.app_review = TRUE AND s.name = requested.name);

    INSERT INTO category (store_id, name)
    SELECT s.id, '커피' FROM store s
    WHERE s.merchant_id = @reviewMerchantId AND s.school_id = @reviewSchoolId AND s.app_review = TRUE
        AND NOT EXISTS (SELECT 1 FROM category c WHERE c.store_id = s.id AND c.name = '커피');

    INSERT INTO menu_item (store_id, name, description, base_price, is_sold_out, status)
    SELECT s.id, '아메리카노', '앱 심사 주문용 메뉴', 1500, FALSE, 'ACTIVE' FROM store s
    WHERE s.merchant_id = @reviewMerchantId AND s.school_id = @reviewSchoolId AND s.app_review = TRUE
        AND NOT EXISTS (SELECT 1 FROM menu_item m WHERE m.store_id = s.id AND m.name = '아메리카노');

    INSERT INTO menu_item_category (menu_item_id, category_id)
    SELECT m.id, c.id FROM store s JOIN category c ON c.store_id = s.id AND c.name = '커피'
    JOIN menu_item m ON m.store_id = s.id AND m.name = '아메리카노'
    WHERE s.merchant_id = @reviewMerchantId AND s.school_id = @reviewSchoolId AND s.app_review = TRUE
        AND NOT EXISTS (SELECT 1 FROM menu_item_category mc WHERE mc.menu_item_id = m.id AND mc.category_id = c.id);

    COMMIT;
    SELECT id AS storeId, name FROM store
    WHERE merchant_id = @reviewMerchantId AND school_id = @reviewSchoolId AND app_review = TRUE ORDER BY id;
END$$
DELIMITER ;

CALL provision_app_review_catalog();
DROP PROCEDURE provision_app_review_catalog;
