-- 을지대학교 교직원 메일 도메인(eulji.ac.kr).
-- V2는 학생 메일(g.eulji.ac.kr)만 넣어서 교직원의 가입 · 비밀번호 재설정 · 재인증이 EV001로 막혀 있었다.
--
-- 누가 배포 전에 손으로 행을 넣어 두었어도 UNIQUE(domain) 위반으로 서버 기동이 멈추지 않게, 없을 때만 넣는다.

INSERT INTO `school_email_domain` (`school_id`, `domain`)
SELECT `id`, 'eulji.ac.kr'
FROM `school`
WHERE `name` = '을지대학교' AND `campus` = '성남캠퍼스'
  AND NOT EXISTS (SELECT 1 FROM `school_email_domain` WHERE `domain` = 'eulji.ac.kr');
