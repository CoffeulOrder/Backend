# 직원 환불·미수령 정리 API (B4·B5)

현재 브랜치 코드 기준 계약이다. 아래 ID·금액·시각·요청 키는 합성 예시이며 실제 계정·주문·PG 설정과 무관하다.
JSON 응답 예시는 공통 응답 봉투의 `data` 내용만 표시한다. 테스트 결과·원격 반영·실제 PG 검증 완료를 뜻하지 않는다.
[PR #30](https://github.com/CoffeulOrder/Backend/pull/30)의 자동 취소 및 앞선 주문 조회·수령 방법 변경이 선행한다.

## 권한과 대상 상태

현재 활성 `STAFF`·`OWNER`만 호출할 수 있다. 토큰 발급 후 바뀐 계정 상태·역할·사업자와 현재 매장 접근 권한도 확인한다.
고객·관리자 역할은 이 직원 환불 API 대상이 아니다. 비배정 직원·다른 사업자 OWNER도 사용할 수 없다.

- 신규 환불 요청 대상: `COMPLETED`, `UNCLAIMED`, `PARTIALLY_REFUNDED`.
- `REFUNDED`는 신규 요청을 받지 않으며 기존 요청 키의 재조회만 허용한다.
- 환불 가능 여부 GET은 접수 이후 직원에게 보이는 다른 상태에도 요약을 제공할 수 있지만 `canRefund=false`다.
- `PENDING_PAYMENT`·`EXPIRED`는 환불 GET·POST에서 `404/OD005`로 제외한다. 승인 결제가 없는 가시 주문은 `404/PY005`다.
- 미수령 정리는 `READY`에서만 새로 수행한다. 이미 정리한 주문의 재전송은 아래 멱등 규칙을 따른다.

## 환불 가능 여부 조회

`GET /api/v1/staff/orders/{orderId}/refund`

서버가 승인 결제 금액·승인 시각·주문의 준비 완료 시각·현재 DB 정책·전체 환불 행을 조회한다. 별도 정책 조회·정책 수정 HTTP API는 추가하지 않는다.

| 필드 | 의미 |
| --- | --- |
| `orderId`, `status` | 주문 식별자와 현재 주문 상태. |
| `approvedAt` | 저장된 결제 승인 시각. 결제 정보이며 환불 기산점이 아니다. |
| `readyAt` | 주문에 저장된 준비 완료 시각. 새 환불 요청의 기산점이다. |
| `policyHours`, `refundableUntil` | 현재 정책 시간과 준비 완료 시각 기준 환불 요청 기한. 준비 시각이 없거나 미래면 기한은 NULL이다. |
| `totalAmount` | 원 결제 금액. 부분 환불 후에도 줄여 저장하지 않는다. |
| `refundedAmount` | 해당 결제의 모든 `SUCCEEDED` 환불 금액 합계. |
| `pendingAmount` | 해당 결제의 모든 `REQUESTED` 환불 금액 합계. |
| `remainingAmount` | `totalAmount - refundedAmount - pendingAmount`. FAILED 금액은 이 산식에 넣지 않는다. |
| `canRefund` | 대상 주문 상태·유효한 준비 시각·기한·양수 잔액을 만족하고 대기·실패 건이 모두 없는지. |
| `hasFailedRefund` | 해당 결제에 `FAILED` 환불 행이 하나라도 있는지. |
| `latestRefundStatus` | 가장 최근 환불 요청 행의 상태. 요청이 없으면 NULL. |

성공 누적액이 3,000원인 10,000원 주문을 다시 조회하는 합성 예시:

```json
{
  "orderId": 700001,
  "status": "PARTIALLY_REFUNDED",
  "approvedAt": "2026-11-29T09:00:00+09:00",
  "readyAt": "2026-11-29T09:10:00+09:00",
  "policyHours": 72,
  "refundableUntil": "2026-12-02T09:10:00+09:00",
  "totalAmount": 10000,
  "refundedAmount": 3000,
  "pendingAmount": 0,
  "remainingAmount": 7000,
  "canRefund": true,
  "hasFailedRefund": false,
  "latestRefundStatus": "SUCCEEDED"
}
```

이 결과는 버튼 표시용 조회다. POST에서 서버가 잠금 후 금액·정책·기한·상태를 다시 검사한다.
클라이언트가 보낸 준비/승인 시각·기한·정책 시간·원금 필드로 서버 판정을 대체하지 않는다. 준비 시각은 주문 모듈이 조회하며 POST에서는 주문 잠금 아래 전달한다.

## 전액·부분 환불 요청

`POST /api/v1/staff/orders/{orderId}/refund`

헤더 `Idempotency-Key`가 필요하다. 합성 예시 키는 `refund-demo-02`다.

| 입력 | 검증·사용 |
| --- | --- |
| `amount` | 양수 JSON 정수, 원 단위. 누락·0·음수·소수·문자열·불리언·int 범위 초과는 입력 오류다. 소수를 절삭하지 않는다. |
| `reason` | 공백뿐인 값은 금지, 서버 문자열 길이 기준 최대 200. enum 코드가 아닌 실제 사유 문자열이다. |
| `customerMemo` | 선택 문자열, 최대 200. 고객·직원 상세의 환불 정보에 노출한다. 공백뿐이면 NULL로 정규화한다. |

UI의 사유 선택은 `음료가 잘못 나왔어요`, `위생 문제가 있어요`, 기타 직접 입력이다.
기타를 선택하면 입력한 사유 본문을 `reason`으로 보낸다. 서버는 세 가지 선택 항목을 enum으로 구분하지 않고 비어 있지 않은 사유 문자열을 검증한다.
사유·메모의 앞뒤 공백은 저장 전 제거하며, 길이 검증은 제거 전 입력에도 적용된다.

```json
{
  "amount": 2000,
  "reason": "음료가 잘못 나왔어요",
  "customerMemo": "해당 음료 금액 일부를 환불합니다."
}
```

요청을 저장한 직후에는 `HTTP 202`, `refundStatus=REQUESTED`다. 이 단계에서 PG 환불 성공을 의미하지 않는다.
원래 성공 누적액 3,000원에 2,000원 요청을 추가한 응답 예시:

```json
{
  "orderId": 700001,
  "status": "PARTIALLY_REFUNDED",
  "refundId": 770002,
  "refundStatus": "REQUESTED",
  "amount": 2000,
  "reason": "음료가 잘못 나왔어요",
  "customerMemo": "해당 음료 금액 일부를 환불합니다.",
  "summary": {
    "orderId": 700001,
    "status": "PARTIALLY_REFUNDED",
    "approvedAt": "2026-11-29T09:00:00+09:00",
    "readyAt": "2026-11-29T09:10:00+09:00",
    "policyHours": 72,
    "refundableUntil": "2026-12-02T09:10:00+09:00",
    "totalAmount": 10000,
    "refundedAmount": 3000,
    "pendingAmount": 2000,
    "remainingAmount": 5000,
    "canRefund": false,
    "hasFailedRefund": false,
    "latestRefundStatus": "REQUESTED"
  }
}
```

### 요청 키와 재전송

- 길이는 1~64, 허용 문자는 영문 대소문자·숫자·`_`·`-`다. 누락·잘못된 형식은 `400/C001`이다.
- 키 범위는 승인 결제별이며 대소문자를 구분한다. 다른 결제에서 같은 키를 사용하는 것과 같은 결제의 키 재사용은 구분된다.
- 같은 키는 동일 직원·동일 금액·정규화된 사유·메모에 사용한다. 하나라도 다르면 `409/PY018`이다.
- 타임아웃·재전송에는 원래 키를 유지한다. 같은 요청으로 새 행이나 PG 취소를 추가 생성하지 않는다.
- 기존 요청 상태가 `REQUESTED`이면 재전송도 202, `SUCCEEDED`·`FAILED`이면 200으로 기존 결과를 돌려준다. HTTP 200만으로 성공을 판단하지 않는다.
- 클라이언트의 요청 키를 PG 키로 그대로 사용하지 않는다. 서버가 별도 PG 멱등 키를 생성해 영속 저장하고 동일 요청의 모든 재시도에 유지한다.

## DB 환불 기한과 동시 요청

`payment_refund_policy`의 `policy_key=STAFF_REFUND` 행에 `refund_window_hours`를 저장한다. 마이그레이션 최초값은 72다.
GET·새 POST에서 현재 행을 매번 읽으며 Java 72시간 fallback·환경 변수·고정 캐시로 대신하지 않는다. 행이 없거나 유효하지 않으면 `503/PY019`로 차단한다.

기한은 `orders.ready_at + 현재 policyHours`이고 **정확한 기한 시각까지** 신규 요청을 허용한다. 기한 이후는 `409/PY015`다.
준비 시각이 없거나 서버 시각보다 미래면 GET은 `canRefund=false`·`refundableUntil=NULL`, 신규 POST는 `409/PY020`이다. 결제 승인·완료·정리 시각을 대신 사용하거나 과거 데이터를 자동 보정하지 않는다.
이미 저장된 동일 키의 요청은 기한 이후에도 재조회할 수 있다. 저장할 때 정책 시간을 `policy_hours_snapshot`에 남긴다.
저장 완료된 요청의 PG 재시도에는 현재 정책 기한을 다시 적용하지 않는다. 기존 요청의 같은 키 재전송도 준비 시각·새 기한으로 소급 차단하지 않는다. 새 코드가 접수된 환불을 취소하거나 같은 키로 새 환불을 만들지 않는다.

주문 → 승인 결제 잠금 순서로 처리해 금액과 중복을 직렬화한다. 다른 요청이 대기 중이면 `409/PY016`, FAILED가 있으면 `409/PY017`로 새 환불을 막는다.
FAILED의 PG 결과는 확인이 필요하므로 실패 금액을 제외한 잔액이 양수여도 새 환불을 허용하지 않는다.
요청 금액이 사용 가능한 잔액보다 크면 `400/PY014`다. 원 결제 금액과 누적 환불액은 서버 DB에서 계산한다.

PG 요청에는 등록 직전의 `원금 - 성공 누적액`을 `pg_remaining_amount`로 저장해 같은 요청 금액·잔액·키로 재전송한다.
로컬 요청 키, 요청 직원, 사유, 고객 메모, 정책 시간 스냅샷은 감사 데이터로 보존한다.

## PG 처리와 성공 표시

요청 트랜잭션은 PG를 호출하지 않는다. 기존 환불 워커가 커밋된 행을 읽고 트랜잭션 밖에서 호출한다.
직원 환불은 `request_type=STAFF_REFUND`, 로컬 주체는 `STAFF`, PortOne 요청 주체는 `ADMIN`이다.

현재 어댑터는 PG 조회의 결제·거래·상점·채널·PG 종류·V2·KRW·원금과 취소 누적액을 검증한다.
취소 응답에서 받은 취소 ID가 다시 조회한 취소 내역에 존재하고, 해당 요청 금액·성공 상태·누적액이 일치해야 성공으로 확정한다.
단순히 취소 합계가 늘었다는 이유만으로 이 요청을 성공으로 처리하지 않는다. 처리 중이거나 조회 반영이 늦으면 기존 행을 재시도한다.

PortOne의 결제 취소와 요청 주체 정의는 [PortOne V2 결제 API](https://developers.portone.io/api/rest-v2/payment)에서 확인할 수 있다.
KG 일반·부분 취소 문서는 취소 사유 `msg`의 제한을 **80 byte**로 명시한다. 이 애플리케이션의 사유 200자 허용은 PG가 원문 200자를 받아준다는 보장이 아니다. [KG이니시스 취소 문서](https://manual.inicis.com/inipaypro/cancel.html)
현재 직원 환불 어댑터는 PG에 고정 사유 `매장 환불 요청`을 보내고 로컬 200자 원문·고객 메모를 그대로 PG에 전송하지 않는다.

| 환불 상태 | FE 표시·처리 |
| --- | --- |
| `REQUESTED` | 환불 처리 중. 성공·전액 환불 완료로 표시하지 않는다. |
| `SUCCEEDED` | 해당 요청이 성공했다. 부분 금액이면 부분 환불로 표시한다. |
| `FAILED` | 확인 필요. 처리 중·성공으로 표시하거나 새 환불 키로 우회하지 않는다. |

금액·문맥 불일치는 워커에서 FAILED로 분리하고, 일시 조회 오류·알 수 없는 결과·처리 중은 같은 키로 재시도한다.
현재 FAILED를 수동 재처리하는 직원 API는 없다.
"전액 환불됐어요"는 `SUCCEEDED`만 보지 말고 누적 성공액이 원금과 같고 대기·실패가 없다는 것까지 확인해 표시한다.

## 주문 상태·조회 필드

| 처리 | 주문 상태·결제 상태 |
| --- | --- |
| 직원 환불 요청 저장·처리 중·실패 | 원래 주문 상태 유지. |
| 직원 환불 성공, 누적 성공액 < 원금 | `PARTIALLY_REFUNDED`, 결제는 `APPROVED` 유지. |
| 직원 환불 성공, 누적 성공액 = 원금 | `REFUNDED`, 결제는 `CANCELED`. |
| 미수령 정리 | `UNCLAIMED`(화면의 정리됨), 결제·환불 변화 없음. |
| 기존 고객 취소·자동 취소·매장 거절 환불 | `CANCELED`·`AUTO_CANCELED`·`REJECTED` 유지. 기존 주문 취소와 직원 환불을 구분한다. |

새 종료 상태는 고객 `HISTORY`, 직원 내역·상세, 회원 진행 중 주문 판정에 반영한다. 진행 중 목록·대기 순번에는 포함하지 않는다.
`UNCLAIMED`·`PARTIALLY_REFUNDED`의 결제 재개 요청은 `VIEW_ORDER`를 반환하며 결제창을 다시 열지 않는다. 전액 환불된 `REFUNDED`는 기존 결제 취소 상태와 같이 재개를 거절한다.
타임라인에 `unclaimedAt`, `partiallyRefundedAt`, `refundedAt`을 추가하고 앞선 완료·준비·정리 시각은 유지한다.
`partiallyRefundedAt`은 최근 부분 성공 시각이다. 여러 부분 환불의 실제 이력은 직원 상세 `history`에서 확인한다.
직원 내역은 해당 상태의 `processedAt`을 제공하며 `summary.unclaimed`, `summary.partiallyRefunded`, `summary.refunded`를 별도로 센다.

고객 주문 상세와 직원 주문 상세의 `refund` 객체는 다음 형태다. `status`·`amount`·사유·메모·`succeededAt`은 최신 요청 행, 금액 합계·실패 여부는 전체 환불 행 기준이다.
기존 `refundStatus`도 최신 요청 상태와 일치한다. 환불 행이 없으면 `refund`는 없을 수 있다.

```json
{
  "refundId": 770002,
  "status": "REQUESTED",
  "amount": 2000,
  "refundedAmount": 3000,
  "pendingAmount": 2000,
  "remainingAmount": 5000,
  "hasFailedRefund": false,
  "reason": "음료가 잘못 나왔어요",
  "customerMemo": "해당 음료 금액 일부를 환불합니다.",
  "succeededAt": null
}
```

고객 `GET /api/v1/orders/{orderId}/payment`의 `refund`도 같은 누적·최신 상태 의미를 사용하지만 해당 객체에는 `refundId`가 없다.
환불 GET의 `approvedAt`·`readyAt`·`refundableUntil`, 주문 타임라인·정리 응답은 KST 오프셋 시각이다. `refund.succeededAt`은 UTC Instant다.
DB는 기존 UTC 저장 방식을 유지한다. 남은 시간·버튼 가능 여부는 서버 정책과 응답을 우선한다.

## 미수령 수동 정리

`POST /api/v1/staff/orders/{orderId}/cleanup` — 본문·요청 키가 필요하지 않다.

직원이 직접 호출한다. `READY`이고 서버 시각이 주문의 `cleanupAvailableAt`에 도달했을 때 정리한다.
기한은 조리 완료 시점에 `readyAt + 매장 보관 시간`으로 계산하고 설정된 마감이 더 이르면 마감으로 제한한다. 기본 보관은 20분이다. 마감이 더 이르지 않으면 09:30 준비 주문은 09:50부터 정리할 수 있다. 기존 준비 주문은 저장된 기한이 없으면 `readyAt + 20분`을 사용한다. 새로 저장한 매장 설정은 이후 준비되는 주문에 적용한다.
주문 상태·`unclaimedAt`·STAFF 상태 이력을 저장한다. 환불은 별도 요청으로 처리한다.

```json
{
  "orderId": 700003,
  "status": "UNCLAIMED",
  "unclaimedAt": "2026-11-29T09:50:00+09:00"
}
```

아직 기한에 도달하지 않았거나 상태가 맞지 않으면 `409/OD006`이다. `data.currentStatus`, 준비 시각이 있으면 `data.cleanupAvailableAt`을 제공한다.

```json
{
  "currentStatus": "READY",
  "cleanupAvailableAt": "2026-11-29T09:50:00+09:00"
}
```

이미 `unclaimedAt`이 기록돼 있으면 200으로 현재 주문 상태와 기존 정리 시각을 반환한다. 정리 후 부분·전액 환불됐더라도 상태를 UNCLAIMED로 되돌리지 않고 이력·환불도 추가하지 않는다.
접근 권한 검사는 재전송에도 적용한다.

### 매장별 픽업 보관 설정

- `GET /api/v1/staff/stores/{storeId}/pickup-hold-settings`는 범위 내 OWNER·STAFF가 조회한다. `PATCH`는 범위 내 OWNER가 전체 요일 설정을 저장한다.
- 응답은 `holdMinutes`, `minHoldMinutes`, `maxHoldMinutes`, `days`를 제공한다. `days`에는 월요일 1부터 일요일 7까지 `openTime`, `closeTime`, `lastOrderTime`, `closed`가 들어간다.
- PATCH가 받는 `holdMinutes`는 최소 5분, 최대는 영업일 중 가장 짧은 `closeTime - lastOrderTime`이다. 매장 일정을 정하기 전에는 기본값 20분을 반환한다. 열려 있는 요일의 마감과 라스트오더를 입력한 뒤 설정을 저장할 수 있다.
- `ready` 응답과 사장님 진행 중 목록의 `cleanupAvailableAt`, 고객 `READY` 상세의 `pickupDeadline`은 같은 저장 시각을 제공한다.

## 주요 오류

| HTTP / 코드 | 의미 |
| --- | --- |
| `400/C001` | 금액 타입·양수·문자열 길이·요청 키 등 입력 오류. |
| `403/C003` | 직원·OWNER 주체가 아님. |
| `403/AUTH_004` | 비활성·변경된 직원 정보 또는 매장 접근 권한 없음. |
| `404/OD005` | 주문 없음 또는 직원 환불 API에서 미결제·만료 주문 제외. |
| `404/PY005` | 승인 결제 정보 없음. |
| `409/OD006` | 신규 환불 대상 상태가 아님, 정리 상태·시간 조건 미충족. |
| `400/PY014` | 사용 가능한 환불 금액 초과. |
| `409/PY015` | 신규 환불 요청 기한 경과. |
| `409/PY016` | 진행 중인 환불 존재. |
| `409/PY017` | 확인 필요한 FAILED 환불 존재. |
| `409/PY018` | 같은 키에 다른 직원·금액·사유·메모를 보냄. |
| `503/PY019` | 현재 DB 환불 정책이 준비되지 않음. |
| `409/PY020` | 신규 환불의 준비 완료 시각이 없거나 미래여서 확인 필요. |
| `503/PY006` | 환불 가능한 PG 실행 설정이 준비되지 않음. |

입력 오류·권한·주문 상태 검사가 먼저 끝나는 경우 금액·기한 오류보다 해당 오류가 우선할 수 있다.

## 마이그레이션·배포 경계

`V4_3__staff_refund_and_unclaimed.sql`은 새 주문 상태·시각, 정책 테이블, 직원 환불 감사·멱등·잔액 스냅샷 컬럼을 추가한다.
기존 `payment_cancel` 행은 삭제·재생성하지 않고 `request_type=ORDER_CANCEL` 기본값으로 유지한다. 신규 직원 환불만 `STAFF_REFUND`다.
합계는 과거 전액 환불을 포함한 모든 행을 사용하고 최신 상태는 요청 ID 역순으로 고른다.

기존 `ck_orders_placed`는 바꾸지 않는다. 아직 반영되지 않은 [PR #21](https://github.com/CoffeulOrder/Backend/pull/21)의 V5가 이 제약을 교체해도 새 상태는 접수 필수 필드를 보유하므로 함께 사용할 수 있다.
V5와 결합할 때 Java 환불 워커의 기존 SYSTEM 조건 `EXPIRED`·`REJECTED`·`AUTO_CANCELED`와 `STAFF_REFUND` 처리 분기를 모두 유지해야 한다.
배포 전 동구와 원격 Flyway 버전·체크섬·적용 순서를 확인한다. 더 높은 버전이 먼저 적용된 DB에 V4_3이 자동으로 적용된다고 가정하지 않는다.

B9 관리자 웹 취소는 유지 여부와 허용 상태가 아직 미확정이며 이 변경에 포함하지 않는다. 매출 집계 B24도 별도 범위다. 고객 사진 첨부 환불 신청·운영팀 심사 API도 이 직원 직접 환불과 별도다.

## 이전 승인시각 기준의 로컬 검증 기록

아래는 준비 완료 기준으로 바꾸기 전 실행 결과다. 현재 변경의 테스트 결과로 사용하지 않는다.

2026-11-29 Java 21·MySQL 8.4.11·UTC의 `clean test` 전체 650건이 통과했다. 실패·오류·스킵은 0이다.
72시간 경계·동적 정책·반복 부분 환불·멱등 재전송·워커 실패/재시도·만료된 작업의 늦은 성공 응답·권한 경합과 기존 취소 경로를 검증했다.
고유 catalog에서 V4.2→V4.3 기존 주문/결제/환불 보존과 미반영 V5 제약 공존을 확인했다. PG 응답은 모의로 검증했으며 실제 PG·앱·원격 DB 적용은 미검증이다.

## 준비 완료 기준 변경 후 회귀 검증

구버전 수령방법 호환과 5분 자동취소를 합친 Java 21·실제 MySQL 8.4·UTC `clean test` 전체 709건이 통과했다(실패·오류·스킵 0). 직원 환불 집중 시험 68건도 통과했다. 승인/완료 시각과 다른 readyAt, 72시간 경계, 준비 시각 누락·미래·위조, 기존 같은 키 재전송·PG 재시도와 원금/누적액 방어를 확인했다. 테스트 프로세스의 Hikari 연결풀은 max=5/min-idle=1이며 제품 설정은 바꾸지 않았다. 신규 고객 사진 환불 신청·실제 PG·앱·원격 DB·머지·배포는 별도다.
