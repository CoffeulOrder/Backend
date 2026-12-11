ALTER TABLE member ADD COLUMN app_review BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE store
    ADD COLUMN app_review BOOLEAN NOT NULL DEFAULT FALSE,
    DROP INDEX uk_store_school_name,
    ADD UNIQUE KEY uk_store_school_name_review (school_id, name, app_review),
    ADD CONSTRAINT ck_store_app_review_open CHECK (NOT app_review OR status = 'OPEN');
ALTER TABLE orders
    ADD COLUMN app_review BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN app_review_next_at DATETIME(6) NULL,
    ADD INDEX idx_orders_app_review_due (app_review, app_review_next_at, id);
ALTER TABLE payment ADD COLUMN app_review BOOLEAN NOT NULL DEFAULT FALSE;
