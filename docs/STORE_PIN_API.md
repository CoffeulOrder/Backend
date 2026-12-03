# 매장 공용 PIN(2차 비밀번호) API — B12

매출 조회와 메뉴 편집처럼 민감한 화면에 들어가기 전에 한 번 더 묻는 매장 단위 비밀번호다.
매장마다 하나이고, 사장님과 그 매장에 배정된 직원이 같은 PIN을 쓴다.

## 흐름

1. 사장님이 PIN을 설정한다 — `PUT /api/v1/staff/stores/{storeId}/pin`
2. 민감한 화면에 들어갈 때 앱이 PIN을 받아 확인을 요청한다 — `POST /api/v1/staff/stores/{storeId}/pin/proofs`
3. 받은 `proof`를 해당 API 요청의 `X-Store-Pin-Proof` 헤더에 싣는다(예: 매출 조회 `GET /api/v1/staff/stores/{storeId}/sales`).
4. 증명이 만료되면(기본 10분) 2번부터 다시 한다.

모든 요청은 직원 Bearer 토큰이 필요하다.

## 정책

| 항목 | 값 |
| --- | --- |
| PIN 형식 | 숫자 4~6자리. 앞자리 0 허용. 전각 숫자·공백 불가 |
| 설정·변경(초기화) | 그 매장 사업자의 사장님(OWNER)만. 이전 PIN을 묻지 않는다 |
| 확인 | 사장님, 그 매장에 배정된 직원(STAFF) |
| 연속 실패 잠금 | 없음 |
| 증명 유효 시간 | 10분 (`coffeul.store.pin.proof-ttl-minutes`, 환경 변수 `STORE_PIN_PROOF_TTL_MINUTES`) |
| 증명이 통하는 범위 | 발급받은 계정 · 매장 · 기능 범위(`SALES` 또는 `MENU_WRITE`) 하나 |
| 증명 폐기 | PIN을 바꾸면 그 매장의 이전 증명은 모두 통과하지 못한다 |
| 저장 | PIN은 bcrypt 해시로만 저장한다. 응답·로그·증명에 PIN이 들어가지 않는다 |

정지된 계정, 역할이나 소속 사업자가 바뀐 계정의 토큰은 모두 `403 AUTH_004`로 막는다.

## 1. 설정 여부 조회

`GET /api/v1/staff/stores/{storeId}/pin` — 사장님 · 배정 직원

```json
{ "code": "SUCCESS", "data": { "configured": true, "updatedAt": "2026-12-03T14:20:00+09:00" } }
```

설정 전이면 `configured: false`, `updatedAt: null`. 앱은 이 값으로 사장님에게 설정을 안내한다.

## 2. 설정 · 변경(초기화)

`PUT /api/v1/staff/stores/{storeId}/pin` — 사장님만

```json
{ "pin": "4321" }
```

응답은 1번과 같은 모양이다. 처음이면 새로 만들고, 이미 있으면 새 값으로 바꾼다.

## 3. PIN 확인 · 증명 발급

`POST /api/v1/staff/stores/{storeId}/pin/proofs` — 사장님 · 배정 직원

```json
{ "pin": "4321", "scope": "SALES" }
```

```json
{
  "code": "SUCCESS",
  "data": {
    "proof": "cDF8N3wxMXxTQUxFU3wxfDE4MDAwMDAwMDA.q0…",
    "scope": "SALES",
    "expiresAt": "2026-12-03T14:30:00+09:00"
  }
}
```

- `scope`: `SALES`(매출 조회) · `MENU_WRITE`(메뉴 편집). 화면마다 따로 받는다.
- 응답은 `Cache-Control: no-store`다. 앱은 증명을 메모리에만 두고 디스크에 저장하지 않는다.
- `proof`는 앱이 해석하지 않는 문자열이다. 만료는 `expiresAt`으로 판단한다.

## 오류

| 상황 | HTTP | code |
| --- | --- | --- |
| 토큰 없음 · 만료 | 401 | `C002` |
| 권한 없음(직원이 설정 시도, 다른 사업자, 배정 안 된 직원, 고객, 정지 계정) | 403 | `AUTH_004` |
| 매장 없음 | 404 | `ST001` |
| PIN 형식 오류(설정), `scope` 누락 · 모르는 값 | 400 | `C001` |
| PIN이 틀림 | 403 | `PIN003` |
| 아직 PIN을 설정하지 않은 매장에서 확인 | 409 | `PIN004` |
| 증명 누락 · 위조 · 만료 · 다른 계정/매장/범위 · PIN 변경으로 폐기 (증명을 요구하는 API에서) | 403 | `PIN001` |

`PIN003`을 받으면 다시 입력받는다. `PIN004`를 받으면 사장님 계정으로 설정하도록 안내한다. `PIN001`을 받으면 3번을 다시 한다.

## 다른 모듈에서 쓰는 법

`store.api.StorePinVerificationPort.requireProof(actor, storeId, scope, proof)`를 부른다. 매장 접근 권한은 부르는 쪽이 먼저 확인한다.
통과하지 못하면 `403 PIN001`을 던진다. 검증은 서명 · 만료 · 계정 · 매장 · 범위 · 현재 PIN 버전을 본다.

## 구현 메모

- 증명은 서버에 저장하지 않는 HMAC-SHA256 서명 토큰이다. 서명 키는 JWT 비밀키에서 파생한 별도 키라서 증명과 access 토큰을 서로 바꿔 쓸 수 없다. 새 환경 변수는 필요 없다.
- `store_pin` 테이블(V9): `store_id` · `pin_hash` · `pin_version` · `updated_by`. PIN을 바꿀 때마다 `pin_version`이 올라가고 증명에 발급 당시 버전이 들어 있다.
- 잠금이 없어서, 그 매장에 접근할 수 있는 직원 토큰을 가진 사람은 PIN을 계속 시도할 수 있다. 4자리면 최대 1만 번이다. bcrypt 확인이 한 번에 수십 ms 걸리는 것 외에 막는 장치가 없다. 운영 전에 시도 횟수 제한을 다시 검토한다.
