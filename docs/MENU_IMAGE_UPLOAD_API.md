# 메뉴 사진 업로드 API (B22)

사장님 앱이 메뉴 사진을 올리고 **키**를 받는다. 이 API는 파일을 올리기만 하고 메뉴는 바꾸지 않는다.
받은 `imageKey`를 메뉴 등록 · 수정 API(B20)에 넘겨야 메뉴에 사진이 붙는다.

## 요청

```
POST /api/v1/staff/stores/{storeId}/menu-images
Authorization: Bearer <직원 access 토큰>
Content-Type: multipart/form-data

file=<사진 파일>
```

| 항목 | 값 |
|---|---|
| 권한 | 그 매장에 배정된 STAFF · 그 사업자의 OWNER · ADMIN |
| 파트 이름 | `file` (하나만) |
| 형식 | JPG · PNG · WEBP |
| 크기 | 5MB 이하 |

형식은 파일 이름이나 `Content-Type`이 아니라 **파일 내용**으로 판별한다. 이름이 `.jpg`여도 내용이 PNG면 PNG로 저장한다.

매 요청마다 현재 직원 계정의 존재·활성 상태와 토큰의 역할·사업자 일치를 확인한 뒤 매장 권한을 검사한다.
발급 후 정지·삭제·역할 변경·사업자 변경된 토큰은 파일을 저장하지 않고 거절한다. 활성 ADMIN의 기존 매장 접근 권한은 유지한다.

Swagger의 요청 본문도 `multipart/form-data`의 바이너리 `file`로 표시한다.
`AuthUser`는 서버가 Bearer 토큰에서 해석하는 인증 정보이므로 query로 보내지 않는다.
실제 요청 처리와 기존 오류 계약은 유지하며, multipart가 아닌 요청은 기존처럼 400 `C001`이다.

## 응답

```json
{
  "status": 200,
  "code": "SUCCESS",
  "message": "사진을 올렸어요.",
  "data": {
    "imageKey": "menus/12/3f2b8c1e-9a4d-4e6f-8b7a-1c2d3e4f5a6b.jpg",
    "imageUrl": "https://d163nh6ptz0dc1.cloudfront.net/menus/12/3f2b8c1e-9a4d-4e6f-8b7a-1c2d3e4f5a6b.jpg"
  }
}
```

| 필드 | 설명 |
|---|---|
| `imageKey` | 메뉴 등록 · 수정 API에 넘길 값. DB에는 이 키만 저장된다 |
| `imageUrl` | 방금 올린 사진을 바로 보여줄 때 쓰는 주소. 고객 메뉴 조회의 `imageUrl`과 같은 규칙으로 만든다 |

## 오류

| 상황 | 응답 |
|---|---|
| 토큰 없음 · 만료 | 401 `C002` |
| 고객 토큰 | 403 `C003` |
| 계정 정지·삭제 · 토큰 발급 후 역할/사업자 변경 | 403 `AUTH_004` |
| 배정되지 않은 매장 · 다른 사업자의 매장 | 403 `AUTH_004` |
| 없는 매장 | 404 `ST001` |
| `file` 파트 없음 · 빈 파일 · multipart가 아님 | 400 `C001` (`errors[0].field` = `file`) |
| JPG · PNG · WEBP가 아님 | 400 `FL001` |
| 5MB 초과 | 413 `FL002` |
| 저장소(S3) 장애 | 503 `FL003` — 같은 파일로 다시 시도하면 된다 |

`FL001`~`FL003`은 이번에 새로 만든 코드다.

## 앱에서 쓸 때

- 사진을 바꿀 때도 같은 API로 새로 올린다. 매번 새 키가 나오고 기존 파일은 덮어쓰지 않는다.
- 아이폰 기본 형식(HEIC)은 받지 않는다. 사진 선택기에서 JPG로 변환해서 보낸다.
- 서버는 사진을 줄이거나 다시 인코딩하지 않는다. 올린 그대로 고객에게 내려가므로 앱에서 긴 변 1,280px 안팎으로 줄여 올리는 것을 권한다.
- 서버는 사진의 촬영 정보(EXIF, 위치 포함)를 지우지 않는다. 앱에서 올리기 전에 제거한다.
- 올리기만 하고 메뉴에 연결하지 않은 파일은 그대로 남는다. 정리는 베타 이후에 한다.

## 메뉴 API(B20)와의 계약

키 형식은 `menus/{storeId}/{uuid}.{jpg|png|webp}`다. 메뉴 등록 · 수정 API는 받은 키를 그대로 믿지 말고
`com.coffeul.file.api.MenuImageKeys.belongsToStore(key, storeId)`로 그 매장에서 올린 키인지 확인한다.
확인하지 않으면 다른 매장의 사진 키나 임의 문자열을 메뉴에 넣을 수 있다.

## 저장 구조 (운영)

| 항목 | 개발 서버 값 |
|---|---|
| 저장소 | S3 `ormo-menu-images-221027285520` (비공개, 서울) |
| 읽기 | CloudFront `d163nh6ptz0dc1.cloudfront.net` (OAC로만 버킷 접근) |
| 서버 권한 | EC2 역할 `ormo-api-ec2`에 `menus/*` 올리기(`s3:PutObject`)만 허용. 읽기 · 삭제 권한은 없다 |
| 캐시 | 키가 매번 새로 생기므로 1년(`immutable`) |
| 설정 | Parameter Store `/ormo/dev/FILE_STORAGE`(`s3`) · `FILE_BUCKET` · `CDN_BASE_URL` → `deploy.sh`가 읽는다 |

`FILE_STORAGE`를 비우면 서버는 컨테이너 안 디스크에 쓴다(로컬 · 테스트용). 그 파일은 HTTP로 내주지 않고 재배포하면 사라진다.

개발용 CloudFront는 `seed/*` 경로만 picsum.photos로 넘긴다. QA 시드 데이터의 사진 키(`seed/ormo-qa-…`)가
같은 `CDN_BASE_URL` 아래에서 열리게 하려는 것이며, 운영 배포에는 넣지 않는다.
