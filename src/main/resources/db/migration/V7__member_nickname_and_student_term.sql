ALTER TABLE `member`
  MODIFY COLUMN `name` VARCHAR(30) NULL,
  ADD COLUMN `nickname` VARCHAR(9) NULL,
  ADD COLUMN `student_verified_at` DATETIME(6) NULL,
  ADD UNIQUE KEY `uk_member_nickname` (`nickname`);

ALTER TABLE `email_verification`
  DROP CHECK `ck_email_verification_purpose`,
  ADD CONSTRAINT `ck_email_verification_purpose` CHECK (`purpose` IN ('SIGNUP', 'PASSWORD_RESET', 'STUDENT_REVERIFY'));
