# iOS 픽업 준비 푸시

일반 주문과 앱 심사용 주문은 같은 `OrderReadyEvent`에서 픽업 준비 푸시를 예약한다. 주문 전이와 발송 대기열 기록은 한 트랜잭션으로 저장된다. 별도 작업이 대기열을 읽어 APNs로 발송하며, 주문이 이미 완료됐거나 기기 등록이 다른 회원으로 바뀌었으면 발송을 종료한다.

고객 앱은 `PUT /api/v1/devices/apns-token`으로 로그인한 회원의 기기를 등록하고 `DELETE`로 해제한다. 요청에는 기기 토큰과 `SANDBOX` 또는 `PRODUCTION`을 보낸다.

## 활성화

- Apple Developer에서 고객 앱 `kr.it.orso.ormo`의 Push Notifications capability와 배포 서명을 확인한다.
- 서버에 `coffeul.notification.apns.enabled=true`, `environment`, `topic`, `team-id`, `key-id`, `private-key`를 설정한다. 모두 `coffeul.notification.apns` 아래 속성이다. APNs 서명 키는 배포의 비밀 설정으로 주입한다.
- 개발용 서명 빌드는 `SANDBOX`, TestFlight 및 App Store 배포 빌드는 `PRODUCTION`으로 테스트한다. 서버 발송 환경과 iPhone 빌드의 환경이 같아야 한다.
- 실기기에 로그인하고 알림을 허용한다. 앱을 백그라운드로 보낸 뒤 픽업 대기 전이에서 알림을 받는지 확인한다. 일반 주문과 앱 심사용 주문을 각각 시험한다. 대기열의 `SENT`는 APNs가 요청을 수락했다는 의미이며, 실기기 수신은 화면에서 확인한다.
