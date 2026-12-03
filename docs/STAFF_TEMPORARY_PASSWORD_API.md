# 직원 임시 비밀번호 API — B10

사장님이 직원 비밀번호를 초기화하면 임시 비밀번호가 나온다. 직원이 그 비밀번호로 로그인하면 앱은 비밀번호 변경 화면부터 보여준다.

## 흐름

1. 사장님이 직원 비밀번호를 초기화한다 — `POST /api/v1/staff/accounts/{staffAccountId}/temporary-password`
2. 응답의 임시 비밀번호를 직원에게 전한다. 이 응답에서만 볼 수 있다.
3. 직원이 임시 비밀번호로 로그인한다 — `POST /api/v1/auth/staff/login`. 응답의 `staff.temporaryPassword`가 `true`다.
4. 앱이 비밀번호 변경 화면을 띄우고 변경을 요청한다 — `POST /api/v1/staff/me/password`
5. 성공하면 임시 표시가 꺼지고, 응답의 새 토큰으로 계속 쓴다.

## 1. 직원 로그인 응답 (바뀐 부분)

`POST /api/v1/auth/staff/login`

```json
{
  "data": {
    "accessToken": "…", "refreshToken": "…", "expiresIn": 3600,
    "staff": { "staffId": 12, "name": "범석관 태블릿", "role": "STAFF", "temporaryPassword": true },
    "stores": [ { "storeId": 1, "name": "범석관점", "status": "OPEN" } ]
  }
}
```

- `staff.temporaryPassword`가 추가됐다. 기존 필드는 그대로다.
- 기존 계정은 모두 `false`다.
- 서버는 임시 비밀번호 상태에서 다른 API를 막지 않는다. 변경 화면으로 보내는 것은 앱이 한다.

## 2. 비밀번호 변경

`POST /api/v1/staff/me/password` — 직원 Bearer (사장님 · 직원 본인)

```json
{ "currentPassword": "k7Pm2xQw9a", "newPassword": "NewPass2026" }
```

```json
{ "status": 200, "code": "SUCCESS", "message": "비밀번호를 바꿨어요." }
```

- 새 비밀번호 규칙: 8자 이상 72바이트 이하, 영문과 숫자를 모두 포함. 지금 쓰는 비밀번호와 같으면 안 된다.
- 성공하면 임시 표시와 기존 refresh 토큰을 정리한다. 앱은 변경 요청에 사용한 세션으로 `POST /api/v1/auth/logout`을 호출하고 로컬 세션을 비운다. 새 비밀번호로 로그인하면 `staff.temporaryPassword`가 `false`다.
- 현재 비밀번호 확인은 직원 로그인과 실패 횟수를 공유한다. 연속 실패로 대기 중이면 `423/STF005`와 `data.retryAfterSeconds`를 반환한다.
- 응답은 `Cache-Control: no-store`다.

## 3. 임시 비밀번호로 초기화

`POST /api/v1/staff/accounts/{staffAccountId}/temporary-password` — 사장님(OWNER)만. 요청 본문 없음.

```json
{ "data": { "staffAccountId": 12, "loginId": "bs-tablet", "password": "k7Pm2xQw9a" } }
```

- 대상은 **같은 사업자의 직원(STAFF) 계정**이다. 사장님 계정은 이 API로 초기화하지 않는다.
- 임시 비밀번호는 서버가 만든 10자다. 헷갈리는 글자(0 · O · 1 · l · I)는 쓰지 않는다. 해시로만 저장하므로 다시 조회할 수 없다. 잃어버리면 다시 초기화한다.
- 대상 계정의 기존 refresh 토큰을 전부 폐기하고, 로그인 실패 횟수와 30초 대기도 지운다.
- 응답은 `Cache-Control: no-store`다. 앱은 임시 비밀번호를 저장하지 않는다.

## 오류

| 상황 | HTTP | code |
| --- | --- | --- |
| 토큰 없음 · 만료, 정지되거나 역할 · 사업자가 바뀐 계정의 토큰 | 401 | `C002` |
| 현재 비밀번호가 틀림 | 400 | `STF001` |
| 새 비밀번호가 규칙에 안 맞음 | 400 | `STF002` |
| 새 비밀번호가 지금 것과 같음 | 400 | `STF003` |
| 필드 누락 | 400 | `C001` |
| 초기화: 사장님이 아님, 대상이 직원 계정이 아님 | 403 | `AUTH_004` |
| 초기화: 대상 계정이 없거나 다른 사업자 소속 | 404 | `STF004` |
| 비밀번호 변경: 현재 비밀번호 재시도 대기 | 423 | `STF005` |

현재 비밀번호 오류는 401이 아니라 400이다. 앱이 세션 만료로 보고 토큰 재발급을 돌리지 않게 하기 위해서다.

## 이번 범위에 없는 것

- 직원 계정을 새로 만드는 API. 지금은 계정을 DB에 직접 넣는다. 그때 임시 비밀번호로 시작시키려면 `staff_account.password_temporary = 1`로 넣으면 된다.
- 사장님 계정의 비밀번호 초기화(운영자 기능).
- 임시 비밀번호 상태에서 다른 API를 서버가 막는 것.

## 구현 메모

- `staff_account.password_temporary`(V10). 기존 행은 `FALSE`.
- `auth.api.RefreshTokenRevoker.revokeAllForStaff` 추가.
- `auth.api.StaffCredentialPort.StaffCredential`에 `passwordTemporary` 추가. 기존 8개 인자 생성자는 그대로 쓸 수 있다.
