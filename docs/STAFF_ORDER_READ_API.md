# 직원 주문 조회 API

이 문서는 사장님 앱 요구사항 B1·B6·B7·B8과 B2 수령방법의 직원 응답 계약을 설명한다. 현재 작업 브랜치의 코드 기준이며 머지·배포 또는 실제 앱 검증 완료를 뜻하지 않는다. 모든 예시의 고객명·ID·주문번호·금액·시각은 합성 데이터다.

## 공통 계약

- 인증은 `Authorization: Bearer <STAFF_ACCESS_TOKEN>`이다. 실제 토큰·로그인 ID·비밀번호는 이 문서에 포함하지 않는다.
- 성공 응답은 공통 `{timestamp,status,code,message,data}` 봉투를 사용한다. HTTP 200, `status=200`, `code=SUCCESS`다. 오류에는 `errors`가 포함될 수 있다.
- `customerName`은 주문에 연결된 회원의 **현재 `member.name`**이다. 주문 시점 이름 스냅샷이 아니다. 메뉴·옵션명 및 가격은 아래의 주문 시점 스냅샷을 사용한다.
- 금액은 원 단위 정수다. `unitPrice`는 옵션 추가금이 포함된 한 개 가격, `lineAmount`는 `unitPrice × quantity`, `totalAmount`는 `subtotalAmount - discountAmount`다.
- `data` 안의 시각은 ISO 8601의 KST 오프셋 `+09:00`으로 내려간다. 발생하지 않은 이벤트 시각, 미지정 수령방법, 없는 거절 사유·환불 상태는 nullable이다. FE는 null과 필드 생략을 모두 값 없음으로 처리한다. 빈 항목·옵션·이력은 `[]`다.
- 활성 목록과 직원 상세에 `data.serverTime`이 있다. 경과시간은 이 서버 시각과 이벤트 시각을 사용해 계산한다. 날짜별 내역에는 `data.serverTime` 필드를 추가하지 않았다. 공통 `timestamp`는 별도 공통 응답 생성 시각이며 그 값에 포함된 오프셋대로 해석한다.
- `requestMemo`는 직원 활성 목록·내역·상세와 고객 주문 상세에서 제거했다. 구버전 주문 생성 요청의 자유 메모는 버리고, 정확한 두 수령방법 태그만 전용 값으로 변환한다. 원문은 새로 저장하거나 응답하지 않는다. 기존 DB 메모는 보존하며 기존 멱등 요청 재전송의 호환 처리를 유지한다.

### 수령방법 B2

고객 주문 생성 `POST /api/v1/orders`가 선택 필드 `fulfillmentType`을 받는다. 직원 API는 저장된 전용 값을 내려준다. 기존 DB의 전용 값이 없고 메모 전체가 앞뒤 공백 제거 후 `[매장 섭취]` 또는 `[테이크아웃]`일 때만 각각 `DINE_IN` 또는 `TAKEOUT`으로 읽는다. DB 값은 바꾸지 않으며 자유 문장·부분 문자열로는 추정하지 않는다.

| 값 | 의미 |
| --- | --- |
| `DINE_IN` | 매장 섭취 |
| `TAKEOUT` | 테이크아웃 |
| null / 필드 생략 | 전용 값과 정확한 옛 태그가 모두 없는 미지정 주문. 어느 방법으로도 임의 추정하지 않는다. |

새 주문에 다른 문자열을 보내면 HTTP 400 / `C001`, 필드 오류의 `field=fulfillmentType`이다. 같은 주문 생성 멱등 키에 다른 수령방법을 보내면 같은 요청으로 취급하지 않는다. 기존 Android는 위 정확한 태그를 `requestMemo`로 보내도 전용 값으로 변환하며, 신형 필드와 동시에 보내면 두 값이 일치해야 한다. 세부 입력·멱등 호환 규칙은 [주문 수령방법과 요청사항 폐기 계약](ORDER_FULFILLMENT_AND_MEMO.md)을 따른다.

## 권한과 조회 범위

세 API 모두 토큰 발급 후 현재 직원 계정의 활성 여부·역할·사업자를 다시 확인한다.

| 주체·상황 | 처리 |
| --- | --- |
| 활성 `STAFF` | `staff_store`에 배정된 매장만 조회 가능 |
| 활성 `OWNER` | 자신의 사업자에 속한 매장 조회 가능. 별도 직원 매장 배정은 필요하지 않음 |
| `STAFF`의 동일 사업자 내 미배정 매장, 다른 사업자의 `OWNER`, 비활성 직원, 토큰과 현재 역할·사업자가 다른 직원 | HTTP 403 / `AUTH_004` |
| `CUSTOMER`, `ADMIN` 등 허용 역할이 아닌 주체 | HTTP 403 / `C003` |
| 인증 없음 | HTTP 401 / `C002` |
| 없는 주문, 상세 허용 상태가 아닌 주문 | HTTP 404 / `OD005` |
| 숫자로 변환할 수 없는 주문 ID | HTTP 400 / `C001` |

직원 상세는 `REQUESTED`, `ACCEPTED`, `MAKING`, `READY`, `COMPLETED`, `CANCELED`, `REJECTED` 상태만 허용한다. `PENDING_PAYMENT`와 `EXPIRED`는 같은 매장 직원에게도 HTTP 404 / `OD005`로 제외한다. 결제 대기 주문을 직원에게 새로 노출하는 API가 아니다.

## 진행 중 주문 목록

`GET /api/v1/staff/stores/{storeId}/orders/active`

`REQUESTED`·`ACCEPTED`·`MAKING`·`READY` 주문을 접수 시각 `placedAt` 오름차순으로 반환한다. 완료·취소·거절·결제대기·만료 주문은 제외한다. 페이지 파라미터는 없다.

| 경로 | 필드 |
| --- | --- |
| `data` | `serverTime`, `orders[]` |
| `orders[]` | `orderId`, `orderCode`, `pickupNo`, `status`, `placedAt`, `elapsedSeconds`, `items[]`, `customerName`, `acceptedAt`, `readyAt`, `totalAmount`, `fulfillmentType` |
| `items[]` | `menuName`, `options: string[]`, `quantity` |

`elapsedSeconds`는 `serverTime - placedAt`의 초 단위 경과시간이다. 수락·준비 이후 경과시간은 각각 `acceptedAt`·`readyAt`을 사용한다. 발생하지 않은 시각을 접수 시각으로 대체하지 않는다.

```json
{
  "timestamp": "2026-11-29T12:10:00+09:00",
  "status": 200,
  "code": "SUCCESS",
  "message": "진행 중 주문을 불러왔어요.",
  "data": {
    "serverTime": "2026-11-29T12:10:00+09:00",
    "orders": [{
      "orderId": 910001,
      "orderCode": "CF-20261129-DEMO001",
      "pickupNo": 7,
      "status": "READY",
      "placedAt": "2026-11-29T12:00:00+09:00",
      "elapsedSeconds": 600,
      "items": [{"menuName": "아메리카노", "options": ["L"], "quantity": 2}],
      "customerName": "테스트고객",
      "acceptedAt": "2026-11-29T12:01:00+09:00",
      "readyAt": "2026-11-29T12:04:00+09:00",
      "totalAmount": 10000,
      "fulfillmentType": "TAKEOUT"
    }]
  }
}
```

## 날짜별 주문 내역

`GET /api/v1/staff/stores/{storeId}/orders?date=2026-11-29`

`date`는 `YYYY-MM-DD` 형식이다. 생략하거나 공백이면 서버의 영업일 시간대(기본 `Asia/Seoul`) 기준 오늘이다. 잘못된 형식은 HTTP 400 / `C001`, `errors[].field=date`다. 주문의 저장된 `business_date`로 조회하며 하루치 전체 목록이다. 내역 주문 간 정렬 순서는 현재 계약에서 보장하지 않는다.

| 경로 | 필드 |
| --- | --- |
| `data` | `businessDate`, `summary`, `orders[]` |
| `summary` | `completed`, `canceled`, `rejected`, `inProgress` |
| `orders[]` | `orderId`, `pickupNo`, `status`, `totalAmount`, `itemSummary`, `placedAt`, `completedAt`, `customerName`, `items[]`, `acceptedAt`, `makingAt`, `readyAt`, `canceledAt`, `rejectedAt`, `processedAt`, `rejectReason`, `rejectReasonDetail`, `fulfillmentType` |
| `items[]` | `menuName`, `options: string[]`, `unitPrice`, `quantity`, `lineAmount` |

`inProgress`는 활성 목록과 같은 네 상태의 건수다. `itemSummary`는 한 줄이면 메뉴명, 여러 줄이면 `첫 메뉴명 외 N건`이다. `N`은 나머지 주문 항목 줄 수이며 총 수량이 아니다.

`processedAt`은 실제 종료 이벤트 시각이다.

| 주문 상태 | `processedAt` |
| --- | --- |
| `COMPLETED` | `completedAt` |
| `CANCELED` | `canceledAt` |
| `REJECTED` | `rejectedAt` |
| `EXPIRED` | 서비스 매핑은 `expiredAt`. 정상 결제대기 만료 주문에는 영업일이 없어 이 내역에 포함되지 않는다. |
| 진행 중 등 나머지 | null / 필드 생략 |

거절 사유 코드는 `SOLD_OUT`, `INGREDIENT_SHORTAGE`, `STORE_BUSY`, `STORE_CLOSING`, `OTHER`다. `rejectReasonDetail`은 저장된 상세 설명이며 고객 요청사항과 다르다. 이 설명을 삭제하는 변경은 아니다. 내역 응답에는 `refundStatus`가 없으며 환불 결과는 직원 상세로 확인한다.

```json
{
  "timestamp": "2026-11-29T12:10:00+09:00",
  "status": 200,
  "code": "SUCCESS",
  "message": "주문 내역을 불러왔어요.",
  "data": {
    "businessDate": "2026-11-29",
    "summary": {"completed": 0, "canceled": 0, "rejected": 1, "inProgress": 0},
    "orders": [{
      "orderId": 910002,
      "pickupNo": 8,
      "status": "REJECTED",
      "totalAmount": 10000,
      "itemSummary": "아메리카노",
      "placedAt": "2026-11-29T12:00:00+09:00",
      "customerName": "테스트고객",
      "items": [{"menuName": "아메리카노", "options": ["L"], "unitPrice": 5000, "quantity": 2, "lineAmount": 10000}],
      "rejectedAt": "2026-11-29T12:02:00+09:00",
      "processedAt": "2026-11-29T12:02:00+09:00",
      "rejectReason": "STORE_BUSY",
      "rejectReasonDetail": "현재 주문이 많아요",
      "fulfillmentType": "TAKEOUT"
    }]
  }
}
```

## 직원 주문 상세

`GET /api/v1/staff/orders/{orderId}`

주문 ID만 받되 해당 주문의 실제 매장으로 권한을 검사한다. 조회 API이며 주문 전이·결제 취소·환불 재시도를 실행하지 않는다.

| 경로 | 필드 |
| --- | --- |
| `data` | `orderId`, `orderCode`, `storeId`, `customerName`, `status`, `pickupNo`, `subtotalAmount`, `discountAmount`, `totalAmount`, `items[]`, `timeline`, `history[]`, `refundStatus`, `rejectReason`, `rejectReasonDetail`, `serverTime`, `fulfillmentType` |
| `items[]` | `menuId`, `menuName`, `options: string[]`, `unitPrice`, `quantity`, `lineAmount`, `optionDetails[]` |
| `optionDetails[]` | `optionItemId`, `groupName`, `name`, `priceDelta` |
| `timeline` | `placedAt`, `acceptedAt`, `makingAt`, `readyAt`, `completedAt`, `canceledAt`, `rejectedAt`, `expiredAt` |
| `history[]` | `fromStatus`, `toStatus`, `actorType`, `reason`, `createdAt` |

- 메뉴·옵션명·추가금·한 개 가격·항목 금액은 주문 시점 저장값이다. 나중에 메뉴 이름·옵션 이름·가격을 바꿔도 주문 내용은 바뀌지 않는다. `menuId`·`optionItemId`는 참조 ID다.
- 메뉴 항목은 주문 항목 ID 오름차순, 각 항목의 옵션은 주문 옵션 ID 오름차순이다. `options`는 `optionDetails[].name`의 동일 순서 요약이다.
- `timeline`은 주문 행의 이벤트 시각이다. `history`는 실제 저장된 처리 기록이며 `createdAt` 오름차순, 같은 시각이면 이력 ID 오름차순이다. 이력이 없는 과거/시험 주문에는 임의 이력을 만들지 않는다.
- `actorType`은 `CUSTOMER`·`STAFF`·`SYSTEM`이다. 응답에는 직원·고객의 actor ID를 추가하지 않았다.
- `refundStatus`는 저장된 환불 요청 결과 `REQUESTED`·`SUCCEEDED`·`FAILED`다. 환불 요청이 없으면 null / 필드 생략이다. 주문 상태와 별개이며 `REQUESTED`를 환불 완료로 표시하지 않는다. `FAILED`도 처리 중으로 임의 변환하지 않는다. 실패 안내·재처리 정책은 별도 협의 대상이다.

```json
{
  "timestamp": "2026-11-29T12:10:00+09:00",
  "status": 200,
  "code": "SUCCESS",
  "message": "주문 상세를 불러왔어요.",
  "data": {
    "orderId": 910002,
    "orderCode": "CF-20261129-DEMO002",
    "storeId": 9001,
    "customerName": "테스트고객",
    "status": "REJECTED",
    "pickupNo": 8,
    "subtotalAmount": 10000,
    "discountAmount": 0,
    "totalAmount": 10000,
    "items": [{
      "menuId": 920001,
      "menuName": "아메리카노",
      "options": ["L"],
      "unitPrice": 5000,
      "quantity": 2,
      "lineAmount": 10000,
      "optionDetails": [{"optionItemId": 930001, "groupName": "사이즈", "name": "L", "priceDelta": 1000}]
    }],
    "timeline": {
      "placedAt": "2026-11-29T12:00:00+09:00",
      "rejectedAt": "2026-11-29T12:02:00+09:00"
    },
    "history": [
      {"fromStatus": "PENDING_PAYMENT", "toStatus": "REQUESTED", "actorType": "SYSTEM", "reason": "결제 확정", "createdAt": "2026-11-29T12:00:00+09:00"},
      {"fromStatus": "REQUESTED", "toStatus": "REJECTED", "actorType": "STAFF", "reason": "현재 주문이 많아요", "createdAt": "2026-11-29T12:02:00+09:00"}
    ],
    "refundStatus": "REQUESTED",
    "rejectReason": "STORE_BUSY",
    "rejectReasonDetail": "현재 주문이 많아요",
    "serverTime": "2026-11-29T12:10:00+09:00",
    "fulfillmentType": "TAKEOUT"
  }
}
```

## 이번 범위와 후속 작업

이번 변경은 조회 응답·직원 상세·수령방법 저장/전달·요청사항 폐기다. 목록의 고객명은 한 번의 회원 배치 조회로, 주문 항목·옵션은 각각 배치 조회로 읽어 주문 수만큼 개별 조회가 증가하지 않도록 한다.

접수 대기 자동 취소는 이 브랜치에 포함된다. 기본 정책은 DB에 저장된 180초이고, 진행 목록의 `requestDeadlineAt`은 서버가 접수 때 저장한 주문별 기한이다. 상태·시각·환불 계약은 [자동 취소 문서](ORDER_REQUEST_TIMEOUT.md)를 따른다. 결제 대기 만료는 별도 작업이다.

준비 후 20분 미수령 수동 정리와 완료·정리 주문의 직원 부분/전액 환불도 이 브랜치의 별도 API에 구현돼 있다. 준비 완료 시각 기준 환불 기한·새 종료 상태·누적 금액 계약은 [직원 환불·정리 문서](STAFF_REFUND_AND_CLEANUP_API.md)를 따른다.

다음 요구사항은 이 브랜치에 포함하지 않는다.

- 관리자 웹 매장 취소와 해당 상태, 사진을 첨부하는 고객 환불 신청·운영팀 심사 API.
- 환불 FAILED의 직원 수동 재처리 API, 시간 정책 설정화와 매장별 보관시간 변경.
- 수락과 제조 시작의 서버 전이 통합, 주문 푸시 발송, 공유 옵션 그룹 전환 및 기타 매장 설정/매출 API.

현재 코드는 B3·B4·B5의 상태를 반환할 수 있으므로 앱의 상태 파서·내역 표시도 맞춰야 한다. B9는 별도 정책 확인 후 진행한다.

## 검증 명령과 코드 근거

실제 MySQL 8.4 Testcontainers를 사용할 수 있는 Docker/Colima와 Java 21 환경에서 저장소 루트에서 실행한다. 아래는 실행 방법이며 통과 결과나 배포 검증 기록이 아니다.

```sh
./mvnw --batch-mode --no-transfer-progress -Duser.timezone=UTC -Dtest=OrderStaffBoardIntegrationTest,OrderStaffDetailIntegrationTest test
./mvnw --batch-mode --no-transfer-progress -Duser.timezone=UTC test
git diff --check
```

조회 회귀 테스트는 실제 고객별 이름 매핑, 메뉴/옵션 스냅샷, 종료 상태별 처리 시각, 처리 이력 정렬, 환불 상태 보존, 현재 계정·매장 권한, 결제대기/만료 상세 제외, 수령방법, 배치 조회 수를 검증하도록 작성했다. 고객 앱·사장님 앱의 화면과 실서버 PG 동작은 별도 통합 검증 대상이다.

계약의 소유 코드는 다음과 같다.

- `order.presentation.OrderStaffBoardController`, `OrderBoardResponse`, `OrderHistoryResponse`
- `order.presentation.OrderStaffDetailController`, `OrderStaffDetailResponse`
- `order.application.OrderStaffBoardService`, `OrderStaffDetailService`, `OrderStaffReadAccess`, `OrderStaffItemsReader`
- `member.api.MemberNameApi`, `member.infrastructure.MemberNameApiImpl`
- `order.presentation.OrderCreateRequest`, `order.application.OrderCreateService`, `RequestHash`
- `payment.api.PaymentCancellationApi`
