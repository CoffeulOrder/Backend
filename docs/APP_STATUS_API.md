# 서비스 점검 · 앱 최소 버전 API (B25)

앱이 켜질 때 로그인 전에 한 번 부른다. 토큰이 필요 없다.

## 요청

```
GET /api/v1/app/status?app=STAFF&platform=ANDROID&version=1.2.0
```

| 파라미터 | 필수 | 값 |
|---|---|---|
| `app` | 선택 | `CUSTOMER`(고객 앱) · `STAFF`(사장님 앱). 대소문자 구분 없음 |
| `platform` | 선택 | `ANDROID` · `IOS`. `app`과 같이 보내야 한다 |
| `version` | 선택 | 지금 설치된 앱 버전. `1` · `1.2` · `1.2.3` 형식. `-beta`, `+45` 같은 꼬리표는 무시한다 |

`app` · `platform`을 안 보내면 점검 정보만 온다.

## 응답

```json
{
  "status": 200,
  "code": "SUCCESS",
  "message": "서비스 상태를 불러왔어요.",
  "data": {
    "maintenance": {
      "active": false,
      "message": null,
      "endsAt": null
    },
    "version": {
      "minimum": "1.2.0",
      "updateRequired": false
    },
    "serverTime": "2026-11-30T15:04:05.123+09:00"
  }
}
```

| 필드 | 설명 |
|---|---|
| `maintenance.active` | `true`면 점검 화면을 띄운다 |
| `maintenance.message` | 점검 화면 문구. `null`이면 앱 기본 문구 |
| `maintenance.endsAt` | 끝나는 예정 시각. 안내용이며 `null`일 수 있다 |
| `version` | `app` · `platform`을 안 보냈으면 `null` |
| `version.minimum` | 최소 버전. 설정이 없으면 `null`(강제 업데이트 없음) |
| `version.updateRequired` | 보낸 `version`이 `minimum`보다 낮으면 `true`. `version`을 안 보냈으면 `null` — 앱이 직접 비교한다 |
| `serverTime` | 서버 시각. 남은 점검 시간은 기기 시계 대신 이 값으로 계산한다 |

## 오류

| 상황 | 응답 |
|---|---|
| `app` · `platform` 값이 목록에 없음 | 400 `C001` |
| `app` · `platform` 중 하나만 보냄 | 400 `C001` |
| `version`만 보냄, 또는 형식이 잘못됨 | 400 `C001` |

`errors[0].field`에 문제가 된 파라미터 이름이 온다.

## 앱에서 쓸 때

- 서버는 점검 중이어도 다른 API를 막지 않는다. 점검 화면을 띄우고 호출을 멈추는 것은 앱의 몫이다.
- 이 API 자체가 실패하면(서버가 내려가 있거나 네트워크 오류) 점검 여부를 알 수 없다. 앱 기본 안내를 띄운다.
- `endsAt`이 지나도 `active`는 자동으로 꺼지지 않는다. 운영자가 끌 때까지 `true`다.

## 값을 바꾸는 방법 (운영)

값은 DB가 아니라 서버 설정이다. 개발 서버는 Parameter Store에 값을 넣고 다시 배포한다. 재배포 동안 서버가 1분쯤 응답하지 않는다.

| Parameter Store 이름 (`/ormo/dev/` 아래) | 예 |
|---|---|
| `APP_MAINTENANCE_ACTIVE` | `true` |
| `APP_MAINTENANCE_MESSAGE` | `서버 점검 중이에요. 잠시 후 다시 열어주세요.` |
| `APP_MAINTENANCE_ENDS_AT` | `2026-12-01T06:00:00+09:00` |
| `APP_MIN_VERSION_CUSTOMER_ANDROID` | `1.2.0` |
| `APP_MIN_VERSION_CUSTOMER_IOS` | `1.2.0` |
| `APP_MIN_VERSION_STAFF_ANDROID` | `1.0.0` |
| `APP_MIN_VERSION_STAFF_IOS` | `1.0.0` |

```sh
aws ssm put-parameter --region ap-northeast-2 --type String --overwrite --name /ormo/dev/APP_MAINTENANCE_ACTIVE --value true
sudo /opt/ormo/Backend/deploy/deploy.sh develop
```

시각이나 버전 형식이 잘못되면 서버가 뜨지 않고, 배포 스크립트가 직전 버전으로 되돌린다.
