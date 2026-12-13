# 학기 경계 재학생 재인증 표시와 관리자 현황 API

회의 결정: 매 학기 3월 1일·9월 1일에 재학생 재인증을 실시한다. 이 문서는 서버가 어떤 계정이 재인증 대상인지
저장해 두는 방식과, 관리자 웹이 그 현황을 읽는 API를 정의한다. 앱이 재인증을 요구받는 방식(AUTH_006)은 바뀌지 않았다.

## 판정과 표시는 따로 둔다

| 구분 | 기준 | 쓰임 |
| --- | --- | --- |
| 판정 | `member.student_verified_at`이 현재 학기(`StudentTerm`) 안에 있는가 | 로그인·토큰 갱신·비밀번호 변경을 막는다. 변경 없음 |
| 표시 | `member.student_reverify_required` (스케줄러가 맞춘 저장값) | 관리자 웹 목록 조회 |

- 앱은 지금처럼 로그인하거나 갱신할 때 `403 AUTH_006`을 받으면 학교 이메일 재인증 화면으로 보낸다. 이 응답은
  계정이 인증을 마칠 때까지 계속 나오므로 "될 때까지 계속 뜨는" 동작은 별도 표시 없이 이미 충족된다.
- 3월 1일·9월 1일 이전에 미리 인증하는 단계는 없다. 학기가 바뀌면 다음 로그인에서 인증한다.
- 표시는 판정의 거울이다. 판정이 바뀌는 경로(재인증 성공, 탈퇴)가 표시도 같이 바꾼다.

## 표시가 바뀌는 경우

| 경로 | 동작 |
| --- | --- |
| 스케줄러 | 활성 계정 중 `student_verified_at`이 없거나 현재 학기 시작 이전이면 `true` |
| 스케줄러 | 표시가 `true`인데 현재 학기에 인증한 계정은 `false` |
| 재인증 성공 (`Member.recordStudentVerification`) | `false` |
| 탈퇴 (`Member.withdraw`) | `false` |
| 신규 가입 | `false` (가입 시 인증을 마친 상태) |

- 탈퇴 계정과 앱 심사 계정(`app_review`이면서 인증 시각이 있는 계정, 로그인 학기 검사를 건너뛴다)은 표시하지 않는다.
- 스케줄러는 매일 00:05 KST에 돈다. 학기 경계가 아닌 날은 바꿀 행이 없고, 같은 시각에 여러 번 돌려도 결과가 같다.
  경계 시각에 서버가 내려가 있었어도 다음 실행이 이어서 맞춘다.
- 설정: `coffeul.student-reverify.reconcile-cron` (기본 `0 5 0 * * *`), 시간대 `coffeul.business-zone` (기본 `Asia/Seoul`).
- 목록은 마지막 스케줄러 실행 기준이다. 경계 직후 00:05 전에는 이전 학기 기준으로 보일 수 있다.

## GET /api/v1/admin/members/student-reverification

권한: `ADMIN` 계정만. 토큰의 역할이 ADMIN이어도 요청 시점에 `staff_account`가 ACTIVE인지 DB에서 다시 확인한다.

| 쿼리 | 기본 | 설명 |
| --- | --- | --- |
| `status` | `ALL` | `ALL` / `REQUIRED`(재인증 필요) / `VERIFIED`(이번 학기 인증 완료) |
| `schoolId` | 없음 | 학교로 좁힌다 |
| `page` | `0` | 0 이상 |
| `size` | `20` | 1 이상 50 이하 |

응답 `data`:

```json
{
  "content": [
    {
      "memberId": 101,
      "schoolId": 3,
      "emailMasked": "mi***@eulji.ac.kr",
      "nickname": "카페러버",
      "studentVerifiedAt": "2026-09-02T10:15:00+09:00",
      "reverifyRequired": false
    }
  ],
  "page": 0,
  "size": 20,
  "hasNext": false
}
```

- 정렬은 `memberId` 오름차순이다. 활성 계정만 나온다.
- 이메일은 앞 두 글자(아이디가 두 글자 이하면 한 글자)만 남기고 가린다. 학교 도메인은 그대로 둔다.
- `studentVerifiedAt`은 인증한 적이 없으면 `null`이다. 비밀번호 해시, 이름, 전체 이메일은 내려보내지 않는다.

| 상황 | 응답 |
| --- | --- |
| 토큰 없음·무효 | `401 C002` |
| ADMIN이 아님, 비활성 운영자 계정, 계정 없음 | `403 C003` |
| `status`가 허용값이 아님, `page < 0`, `size`가 범위 밖 | `400 C001` (`errors`에 필드 이름) |
