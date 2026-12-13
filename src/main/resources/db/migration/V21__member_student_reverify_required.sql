-- 학기 경계(3/1·9/1)에 재학생 재인증이 필요한 계정을 스케줄러가 비춰 두는 저장값.
-- 로그인·갱신을 막는 판정 기준은 계속 student_verified_at과 현재 학기의 비교이고,
-- 이 컬럼은 그 결과를 관리자 목록에서 조회하려고 저장해 둔다.
ALTER TABLE `member`
  ADD COLUMN `student_reverify_required` BOOLEAN NOT NULL DEFAULT FALSE;
