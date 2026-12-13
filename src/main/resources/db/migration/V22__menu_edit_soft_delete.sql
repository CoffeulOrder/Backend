-- B-2 점주 앱 메뉴 편집: 메뉴 삭제(소프트)와 옵션 그룹·항목 제거(소프트).
-- order_line.menu_item_id · order_line_option.option_item_id가 FK라서 이미 주문에 쓰인 행은 지울 수 없다.
-- 그래서 행은 남기고 "지워진" 표시만 한다. 고객 · 주문 · 점주 목록은 지워진 행을 읽지 않는다.

-- 1) 메뉴 상태에 DELETED 추가. HIDDEN(고객에게만 숨김, 점주 목록에는 남음)과는 다르다.
--    pre_delete_status는 복구할 때 삭제 직전 상태(ACTIVE/HIDDEN)로 되돌리려고 남긴다.
ALTER TABLE menu_item DROP CHECK ck_menu_item_status;
ALTER TABLE menu_item
  ADD CONSTRAINT ck_menu_item_status CHECK (status IN ('ACTIVE','HIDDEN','DELETED')),
  ADD COLUMN pre_delete_status VARCHAR(10) NULL COMMENT '삭제(DELETED) 직전 상태. 복구할 때 되돌린다',
  ADD CONSTRAINT ck_menu_item_pre_delete_status CHECK (pre_delete_status IS NULL OR pre_delete_status IN ('ACTIVE','HIDDEN'));

-- 2) 메뉴 이름 유일성은 삭제되지 않은 메뉴끼리만 지킨다(삭제된 메뉴의 이름은 다시 쓸 수 있다).
--    active_name은 삭제되면 NULL이 되는 생성 컬럼이고, MySQL 유니크 키는 NULL을 여러 개 허용한다.
ALTER TABLE menu_item
  ADD COLUMN active_name VARCHAR(50) GENERATED ALWAYS AS (IF(status = 'DELETED', NULL, name)) STORED
    COMMENT '삭제되지 않은 메뉴의 이름(유니크 키용 생성 컬럼). 직접 쓰지 않는다';
ALTER TABLE menu_item
  DROP INDEX uk_menu_item_store_name,
  ADD UNIQUE KEY uk_menu_item_store_active_name (store_id, active_name);

-- 3) 옵션 그룹 · 항목 제거 표시. 같은 이름을 다시 넣으면 새 행 대신 이 행을 되살린다(기존 유니크 키 유지).
ALTER TABLE option_group ADD COLUMN deleted_at DATETIME(6) NULL COMMENT '제거 시각(UTC). NULL이면 사용 중';
ALTER TABLE option_item ADD COLUMN deleted_at DATETIME(6) NULL COMMENT '제거 시각(UTC). NULL이면 사용 중';
