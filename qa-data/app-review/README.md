# 앱 심사용 주문 환경

심사용 매장은 `Test Cafe`, `범석관 커플`, `뉴밀레니엄센터 커플`이다. 각각 전용 사업자 아래에서 24시간 주문을 받는다. 시드의 기본 메뉴는 1,500원 아메리카노다. 일반 고객은 심사용 매장·메뉴·주문 API에 접근할 수 없고, 심사용 계정으로는 일반 매장에서 주문할 수 없다. 사장님 앱의 로그인 응답·매장 목록·주문 접근에서 심사용 매장을 제외한다.

## 데이터 준비

1. 적용 DB에 `V11__app_review_orders.sql`이 반영됐는지 확인한다.
2. 학교 인증이 완료된 별도 심사용 계정 두 개의 회원 ID와 전용 사업자 ID를 준비한다. 동일 사업자에 운영 매장, 직원 또는 정산 이력이 있으면 시드가 중단된다.
3. 같은 DB 세션에 `@reviewSchoolId`, `@reviewMerchantId`, `@reviewMemberOneId`, `@reviewMemberTwoId`를 지정한 후 [`provision.sql`](provision.sql)을 실행한다. SQL은 두 계정의 일반 주문 이력이 없는지 확인하고 매장 세 곳과 메뉴를 만든다. 운영 집계 쿼리에는 `orders.app_review = FALSE`, PG 집계 쿼리에는 `payment.app_review = FALSE` 조건을 적용한다.
4. 기존 데모 매장 정리는 앱 심사 환경과 대상 매장 ID를 확인한 뒤 진행한다. 같은 이름의 심사용/일반 매장은 각각 고유한 ID를 가진다.

## 결제 활성화

PortOne 콘솔의 전용 테스트 채널에서 실청구 없이 결제·취소를 검증한 거래를 준비한다. 배포에서 `coffeul.app-review.enabled=true`, `coffeul.app-review.portone-store-id`, `coffeul.app-review.portone-channel-key`, `coffeul.app-review.portone-proof-payment-id`를 설정한다. 전용 사업자의 `merchant_pg`에는 이 테스트 채널을 연결한다. 서버는 검증 거래를 읽기 전용으로 조회하고 `channel.type=TEST`, 상점 ID, 채널 키, PG 모듈을 확인한다. 검증할 수 없으면 심사용 결제창 요청에 `503/PY006`을 반환한다.

## 검증

- 두 계정으로 로그인하고 심사용 매장 세 곳을 확인한다. 하나를 탈퇴시킨 뒤 다른 계정으로 로그인한다.
- 국내 카드 앱이 없는 iPhone에서 결제한다. 결제 완료 직후 `REQUESTED`, 이후 30초·20초·30초·60초 간격으로 `ACCEPTED`, `MAKING`, `READY`, `COMPLETED`가 표시되는지 확인한다. 다음 단계의 기한은 서버에 직전 전이 시각과 함께 저장된다.
- 두 주문을 동시에 넣고 한 주문은 수락 전에 취소한다. 취소 주문의 전이가 중단되고 환불이 `SUCCEEDED`인지 확인한다. 다른 주문은 `COMPLETED`까지 확인한다.
- 픽업 준비 푸시는 일반 주문과 같은 `OrderReadyEvent`에서 시작한다. 실기기에서 만료되지 않은 푸시 토큰으로 수신한 뒤 사장님 앱 보드와 실제 매출·정산에서 심사용 주문이 제외되는지 확인한다.
