-- B10 임시 비밀번호. 사장님이 직원 비밀번호를 초기화하면 TRUE, 본인이 비밀번호를 바꾸면 FALSE.
-- 기존 계정은 모두 FALSE로 시작한다(지금 쓰는 비밀번호를 그대로 쓴다).
ALTER TABLE staff_account
    ADD COLUMN password_temporary BOOLEAN NOT NULL DEFAULT FALSE COMMENT '임시 비밀번호 여부 — 로그인 응답으로 앱에 알린다' AFTER password_hash;
