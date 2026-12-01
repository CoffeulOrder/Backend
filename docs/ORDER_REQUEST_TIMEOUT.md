# 접수 대기 자동 취소 (B3)

현재 브랜치의 구현 계약이다. 테스트 결과·원격 반영·배포 완료를 뜻하지 않는다.
사장님 주문 조회와 수령 방법을 추가한 [PR #29](https://github.com/CoffeulOrder/Backend/pull/29)가 선행한다.

기본 접수 대기 시간은 180초다. 12/1 정책 정정에 따라 `order_request_timeout_policy`의 `ORDER_ACCEPTANCE` 행에서 `timeout_seconds`를 관리한다. 운영 환경별 정책 변경은 해당 DB에서 수행한다.

결제 확인 후 주문을 접수할 때 DB의 현재 값을 읽어 `placedAt + timeout_seconds`를 `orders.request_deadline_at`에 저장한다. 정책값을 변경하면 이후 접수되는 주문부터 적용된다. 기존 주문의 저장된 기한은 앱 재연결·서버 재시작·정책 변경 뒤에도 유지한다.

## 취소 대상과 처리 시각

- 결제가 확인돼 매장에 접수된 `REQUESTED` 주문만 대상이다. 기준은 주문 생성 시각이나 결제 대기 만료 시각이 아닌 `placedAt`이다.
- `requestDeadlineAt <= 작업 기준 시각`이면 대상이다. 저장된 기한과 정확히 같은 시각도 포함한다.
- 상태를 `AUTO_CANCELED`로 바꾸고 실제 처리 시각을 `autoCanceledAt`에 기록한다. 고객 취소의 `CANCELED`·`canceledAt`과 구분하며 접수 시각·영업일·픽업 번호는 유지한다.
- 작업은 기본 초기 대기 10초, 이전 실행 종료 후 10초 간격으로 동작한다. 실제 상태 저장은 실행 주기·배치 처리·오류에 따라 기한 뒤에 일어날 수 있다. `autoCanceledAt`은 실제 취소 처리 시각이다.
- 이미 수락·제조·준비·완료·고객 취소·거절·자동 취소된 주문과 결제 대기·만료 주문은 처리하지 않는다.
- V8은 기존 `REQUESTED` 주문에 접수 시각과 초기 DB 정책값으로 기한을 채운다. 배포 시점에 기한을 넘긴 기존 `REQUESTED` 주문도 첫 작업부터 처리 대상이다. 이미 처리된 주문의 상태·시각·사유는 보존한다.

## 원자성·경합·배치

`OrderRequestTimeoutService.cancelIfOverdue(orderId, now)`는 주문별 `REQUIRES_NEW` 트랜잭션을 사용한다.
주문 행을 `FOR UPDATE`로 잠근 뒤 현재 상태와 저장된 기한을 다시 확인하고 아래 내용을 함께 커밋한다.

1. `REQUESTED → AUTO_CANCELED`, `auto_canceled_at` 기록.
2. 주문 금액 전액에 대한 환불 요청 저장. 요청 주체는 `SYSTEM`이며 사유에는 해당 주문의 접수 대기 시간이 반영된다.
3. 같은 사유와 `SYSTEM` 주체의 상태 변경 이력 저장.

환불 요청이나 이력 저장이 실패하면 주문 상태까지 롤백된다. SYSTEM 작업은 고객·직원 계정의 활성 여부를 조건으로 사용하지 않는다.
수락·고객 취소·거절은 같은 주문 잠금을 사용한다. 기한 전에 확정된 상태 전이는 유지한다. 아직 `REQUESTED`인 주문에서 저장된 기한부터 세 동작은 `409/OD006`으로 차단한다.
배치 전 409에는 실제 `currentStatus=REQUESTED`, `requestDeadlineAt`, `cancelable=false`를 제공한다. 배치가 상태를 저장한 뒤에는 `currentStatus=AUTO_CANCELED`다. 상태·이력·환불 요청 저장은 같은 배치 트랜잭션이 담당한다.

`OrderRequestTimeoutJob.cancelOverdue(now)`는 호출당 기준 시각을 고정하고 `(requestDeadlineAt, id)` 오름차순으로 조회한다.
성공·상태 변경에 따른 건너뜀·건별 실패 모두 커서를 전진시켜 같은 실행에서 동일 실패 행을 반복 처리하지 않는다.
한 건의 실패는 고정 문구와 주문 식별자만 기록하고 다음 주문을 처리한다. 실패한 주문이 계속 대상이면 다음 실행에서 다시 시도한다.
배치 수 상한에 도달하면 해당 실행을 종료한다.

## 비동기 환불과 화면 표시

자동 취소 트랜잭션은 PG를 호출하지 않는다. 기존 `PaymentCancellationProcessor`가 커밋된 환불 요청을 읽어 트랜잭션 밖에서 PG를 호출한다.
기존 환불 멱등 키, 작업 리스, 재시도 경로를 사용한다. 이미 저장된 환불 사유는 그대로 재시도한다. 환불이 성공해도 주문은 `AUTO_CANCELED`를 유지한다.

| `refundStatus` | 화면에서 구분할 의미 |
| --- | --- |
| `REQUESTED` | 환불 처리 중. 아직 완료됐다고 표시하지 않는다. |
| `SUCCEEDED` | 환불 성공. 결제 상태는 `CANCELED`로 기록된다. |
| `FAILED` | 확인이 필요한 실패. 처리 중이나 성공으로 표시하지 않는다. |

일시 오류·결과 불명확 건은 기존 워커가 재시도한다. 금액·결제 문맥 불일치 등으로 `FAILED`가 된 건은 현재 자동 재시도 대상이 아니다.
**현재 `FAILED` 환불을 수동 재처리하는 API는 없다.** 운영 확인과 원인 조치가 필요하며 이 문서가 임의 DB 수정이나 재환불을 승인하지 않는다.

## 고객·직원 조회 계약

- 고객 목록의 `ALL`·`HISTORY`에 `AUTO_CANCELED`를 포함하고 `ACTIVE`에서는 제외한다. 고객 상세의 `cancelable`은 `REQUESTED` 주문의 저장된 기한부터 `false`이며, 자동취소 이후에는 `timeline.autoCanceledAt`과 `refundStatus`를 제공한다.
- 직원 진행 목록의 `requestDeadlineAt`과 `serverTime`으로 연결 복구 뒤 대기 기한을 표시한다.
- 직원 진행 중 목록에서는 제외한다. 날짜별 내역에 `AUTO_CANCELED`, `autoCanceledAt`, `processedAt=autoCanceledAt`을 제공한다.
- 직원 내역의 기존 `summary.canceled`는 고객 취소만 센다. 별도 `summary.autoCanceled`로 자동 취소 건수를 제공한다.
- 직원 상세는 `timeline.autoCanceledAt`, SYSTEM 처리 이력, `refundStatus`를 제공한다. 기존 고객 취소·거절 시각 필드를 자동 취소 시각으로 덮어쓰지 않는다.
- 회원의 진행 중 주문 집계에서는 종료 상태로 취급한다. 기존 매장 진행 중 주문 집계와 대기 순번에서도 제외한다.
- FE는 새 상태를 고객 취소와 구분해야 한다. 진행 중 카드가 사라지거나 `OD006`이 발생했을 때 무조건 고객 취소 문구를 표시하면 안 된다.

## 실행 설정과 시계

| 설정 키 | 기본값 | 동작 |
| --- | --- | --- |
| `coffeul.order.request-timeout.enabled` | `true` | 스케줄러 진입점의 자동 실행 여부. |
| `coffeul.order.request-timeout.interval-ms` | `10000` | 이전 실행 종료 후 다음 실행까지 대기 시간. |
| `coffeul.order.request-timeout.initial-delay-ms` | `10000` | 최초 실행 전 대기 시간. |
| `coffeul.order.request-timeout.batch-size` | `100` | 한 번에 조회할 후보 수. 코드에서 1~1000으로 제한. |
| `coffeul.order.request-timeout.max-batches` | `100` | 한 실행의 최대 배치 수. 코드에서 1~1000으로 제한. |

위 설정은 작업 실행을 제어한다. 접수 대기 시간은 DB 정책에서 결정하며 결제 대기 만료·PG 서명 검증·픽업 보관시간과 별개로 적용한다.
주입된 `Clock` 빈이 있으면 사용하고 없으면 `Clock.systemUTC()`를 사용한다.
테스트에서는 `enabled=false`로 자동 실행만 막고 `cancelOverdue(now)`나 `cancelIfOverdue(orderId, now)`에 고정 시각을 직접 전달할 수 있다.
DB 시각은 기존 UTC 저장 방식을 사용하고 API 시각은 기존 KST 변환을 따른다.

## 마이그레이션·기존 PR과의 결합

`V4_2__order_request_timeout.sql`은 `auto_canceled_at`, 새 상태 허용, 독립 제약 `ck_orders_auto_canceled`, `(status, placed_at, id)` 인덱스를 추가한다.
`AUTO_CANCELED`는 자동 취소 시각과 접수 시각·영업일·픽업 번호를 모두 요구한다. 다른 상태의 자동 취소 시각은 NULL이어야 한다.
**기존 `ck_orders_placed`는 수정하지 않는다.**

V8은 초기 정책 180초, 접수 기한 컬럼, `(status, request_deadline_at, id)` 후보 조회 인덱스를 추가한다. 기존 `REQUESTED`만 접수 기한을 채우며, 기존 종료 이력의 기한을 추정해 저장하지 않는다. V8 이후 `REQUESTED`에는 접수 기한이 필수다. 접수 기한을 저장하지 않는 이전 서버는 V8이 적용된 DB에 주문 접수를 쓰지 않도록 배포 순서를 맞춘다.

아직 반영되지 않은 [PR #21](https://github.com/CoffeulOrder/Backend/pull/21)의 V5는 접수 전 `REJECTED`를 허용하도록 `ck_orders_placed`만 교체한다.
B3는 이미 접수된 주문이므로 V5의 접수 필드 필수 조건을 충족하고 독립 자동 취소 제약도 유지된다.
따라서 SQL은 `V4_1 → V4_2 → V5` 순서로 공존할 수 있다. 실제 배포 전 원격 Flyway 이력과 적용된 버전·체크섬을 담당자가 확인해야 한다.
이미 더 높은 버전이 적용된 DB에 낮은 번호를 그대로 추가 적용할 수 있다고 가정하거나 실행 중인 마이그레이션 파일을 임의 수정하지 않는다.

Java 환불 워커 결합에는 별도 주의가 필요하다. 현재 B3의 `dueIds`·`claim`은 SYSTEM의 `EXPIRED`·`AUTO_CANCELED`를 처리하고 #21은 SYSTEM의 `EXPIRED`·`REJECTED`를 처리한다.
**#21 결합 시 두 메서드 모두 SYSTEM 조건을 `EXPIRED`·`REJECTED`·`AUTO_CANCELED`의 합집합으로 유지해야 한다.** SQL 공존만 확인하고 어느 한쪽 Java 변경을 덮어쓰면 환불 요청이 저장돼도 워커에서 처리하지 못할 수 있다.

## 검증 항목

- 기본 180초와 다른 DB 정책값에서 기한 직전·정확한 경계·경과 후 판정, 대상 외 상태, 처리 시각 기록.
- 정책 변경 전 접수된 주문의 기존 기한 보존, 변경 후 접수된 주문의 새 기한 적용, V7에서 V8로 올릴 때 기존 `REQUESTED` 보정.
- 수락·고객 취소·거절과의 경합, 여러 작업자의 같은 주문 처리, 반복 실행의 중복 방지.
- 환불 요청 저장 후 실패와 이력 저장 실패의 전체 롤백, 실패 주문 이후 다음 주문 처리와 다음 배치 커서 전진.
- PG 처리 중·일시 오류·재시도·성공·확인 필요 실패, 요청 주체·금액·사유·멱등 키.
- 고객·직원 조회와 집계, 종료 상태 처리, 기존 고객 취소와 구분.
- 기존 DB의 `V4_1 → V4_2` 업그레이드와 V5 결합 시 제약·환불 워커 조건 보존.

미수령·완료 후 환불·관리자 웹 취소 정책은 이 변경에 포함하지 않는다.

팀의 실제 앱·개발 서버 통합 시험에서는 180초가 아닌 정책값으로도 `requestDeadlineAt`의 표시, 재연결 복원, 수락·거절 차단을 확인한다. 아래 10분·5분 검증 기록은 당시 고정 정책에 대한 결과다.

## 이전 10분 정책의 로컬 검증 기록

아래는 5분 변경 전의 실행 기록이다. 현재 5분 변경을 검증한 결과로 사용하지 않는다. 변경 후 Java/MySQL 회귀 시험은 별도로 실행해야 한다.

Java 21·실제 MySQL 8.4·UTC JVM에서 `clean test` 전체 491건 통과, 실패·오류·스킵 0이다. 자동취소 및 SQL 호환 시험은 이 중 26건이며 별도 실행에서도 모두 통과했다. PG 응답만 모의했고 실제 앱·원격 PG·원격 DB 적용·배포는 수행하지 않았다.

별도 격리 catalog에서 V4.1의 기존 주문을 V4.2로 업그레이드하고 #21의 V5 SQL을 적용해 데이터 보존·자동취소 제약 공존을 확인했다. 미반영 #21·#23의 Java 코드까지 합친 최종 통합 회귀는 실제 결합 후 별도로 진행한다.

## 5분 변경 후 회귀 검증

구버전 수령방법 호환 변경을 합친 Java 21·실제 MySQL 8.4·UTC `clean test` 전체 545건이 통과했다(실패·오류·스킵 0). 5분 집중 시험은 26건 통과했다. 테스트 프로세스의 Hikari 연결풀 max=5/min-idle=1만 지정했으며 제품 설정은 바꾸지 않았다. 실제 앱·원격 PG·DB 적용·머지·배포는 별도다.
