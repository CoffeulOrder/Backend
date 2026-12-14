# 사장님 메뉴 관리 API — MS-12·13·14 품절, B-2 메뉴 편집

- **MS-12~14(품절)**: 고객 메뉴 조회·주문 검증이 읽는 기존 `is_sold_out` 값을 변경한다. 마이그레이션이나 PG 설정이 필요하지 않다.
- **B-2(메뉴 편집)**: 메뉴 생성·수정·삭제·복구와 옵션 그룹 생성. **DB 마이그레이션 `V22`가 필요하다**(아래 [B-2 메뉴 편집](#b-2-메뉴-편집)).
- 코드 반영·배포 여부는 해당 PR과 개발 서버에서 별도로 확인한다.

## 권한

- 활성 `STAFF` 계정으로 로그인한 `OWNER`·`STAFF`만 사용한다. CUSTOMER·ADMIN·다른 주체의 토큰은 403이다.
- 계정의 현재 활성 상태·역할·사업자가 토큰과 일치해야 한다. 정지되거나 역할/소속이 바뀐 계정의 이전 토큰은 사용할 수 없다.
- OWNER는 같은 사업자의 매장, STAFF는 배정된 매장만 접근한다. 매장 영업 상태와 무관하게 관리할 수 있다.
- 변경할 메뉴 또는 옵션의 실제 매장 소속도 확인한다. 경로의 storeId만 바꿔 다른 매장 항목을 수정할 수 없다.

## MS-12 관리용 메뉴 목록

`GET /api/v1/staff/stores/{storeId}/menus`

Bearer 인증이 필요하다. 성공은 200이며 공통 응답의 `data`는 아래 배열이다.
메뉴 생성·수정·복구(B-2)도 같은 모양의 메뉴 한 개를 돌려준다.

```json
[
  {
    "menuId": 1,
    "name": "카페라떼",
    "status": "ACTIVE",
    "soldOut": false,
    "optionGroups": [
      {
        "optionGroupId": 2,
        "name": "사이즈",
        "options": [
          {"optionItemId": 3, "name": "R", "soldOut": false, "priceDelta": 0}
        ],
        "required": true,
        "maxSelect": 1
      }
    ],
    "price": 2500,
    "description": "진한 에스프레소와 우유",
    "imageKey": "menus/3/6f1c9a52-0a4e-4d6a-9d57-1b1f8a3c2e10.jpg",
    "imageUrl": "https://cdn.example.com/menus/3/6f1c9a52-0a4e-4d6a-9d57-1b1f8a3c2e10.jpg",
    "categoryIds": [1]
  }
]
```

- `price`·`description`·`imageKey`·`imageUrl`·`categoryIds`·그룹의 `required`·`maxSelect`·옵션의 `priceDelta`는 B-2에서 추가됐다(앱은 `price`가 오면 메뉴 편집을 지원하는 서버로 본다). 사진·설명이 없으면 `imageKey`·`imageUrl`·`description`은 `null`, 분류가 없으면 `categoryIds`는 `[]`.
- 숨김 메뉴도 포함하며 메뉴 상태와 품절 여부는 별도다. 품절 변경이 메뉴를 공개하거나 숨기지는 않는다.
- **삭제된 메뉴(`DELETED`)와 제거된 옵션 그룹·옵션은 목록에 나오지 않는다.** 삭제된 메뉴·제거된 옵션에 품절 변경을 보내면 404·C004다.
- 메뉴·그룹·옵션은 각각 `sortOrder`, 동일 순서일 때 `id` 순이다. 빈 매장은 빈 배열, 옵션 없는 메뉴는 `optionGroups: []`다.
- 여러 메뉴의 그룹·옵션을 일괄 조회한다. 반환된 `menuId`·`optionItemId`를 아래 변경 API에 사용한다.

## MS-13 메뉴 품절 변경

`PATCH /api/v1/staff/stores/{storeId}/menus/{menuId}/sold-out`

```json
{"soldOut": true}
```

200 응답의 data:

```json
{"menuId": 1, "soldOut": true}
```

## MS-14 옵션 품절 변경

`PATCH /api/v1/staff/stores/{storeId}/option-items/{optionItemId}/sold-out`

요청은 MS-13과 같다. 200 응답의 data:

```json
{"optionItemId": 3, "soldOut": true}
```

두 변경 API에서 `false`를 보내면 품절을 해제한다. Boolean 값은 필수이며 누락·null·잘못된 JSON은 400이다.
같은 값으로 재요청하면 200과 현재 값을 반환한다. 항목을 잠근 뒤 변경하며 이름·가격·공개 상태·매장/그룹 소속은 변경하지 않는다.

## B-2 메뉴 편집

점주(매장) 앱이 메뉴를 직접 고친다. 계약의 기준은 앱 `ServerMenuRepository.kt`다. 사진은 기존 `POST /api/v1/staff/stores/{storeId}/menu-images`([MENU_IMAGE_UPLOAD_API.md](MENU_IMAGE_UPLOAD_API.md))로 먼저 올려 받은 `imageKey`를 쓴다. 분류 목록은 공개 `GET /api/v1/stores/{storeId}/categories`다.

### 공통 규칙

| 항목 | 내용 |
| --- | --- |
| 인증 | 활성 `OWNER`·배정된 `STAFF`의 Bearer. 위 [권한](#권한)과 같다. |
| 매장 2차 비밀번호 증명 | 헤더 `X-Store-Pin-Proof` 필수(`STORE_PIN_API.md`의 증명, 범위 `MENU_WRITE`). 없거나 만료·폐기·다른 매장·다른 계정이면 403·`PIN001`. |
| **영업 상태** | 매장이 **마감(`CLOSED`)일 때만** 쓸 수 있다. 영업 중(`OPEN`)·잠시 중지(`PAUSED`)면 409·`MN004` "마감한 뒤에 바꿀 수 있어요." (앱의 "마감한 뒤 고칠 수 있어요" 잠금과 같은 규칙. **품절 변경(MS-13·14)은 영업 중에도 된다.**) |
| 검사 순서 | 권한(401/403/404 ST001) → PIN 증명(`PIN001`) → 영업 상태(`MN004`) → 입력 검증(400 `C001`) → 메뉴 소속(404 `MN001`) → (수정) 바뀐 사진 키 검사(400 `C001`) → 이름 중복(409 `MN003`) |
| 동시성 | 메뉴 행을 잠그고 고친다. 같은 이름을 동시에 만들면 하나만 성공하고 나머지는 409·`MN003`. 영업 상태는 **공유 잠금으로 읽어** 편집이 끝나기 전에는 재오픈이 기다리고, 재오픈이 먼저 커밋됐다면 편집은 409·`MN004`다. 락을 쥔 뒤 옵션 그룹·옵션은 잠금 읽기로 읽어서, 락을 기다리는 동안 다른 요청이 커밋한 그룹도 반영한다. |

### `POST /api/v1/staff/stores/{storeId}/menus` — 메뉴 생성 (201)

```json
{
  "name": "바닐라 라떼",
  "price": 4500,
  "description": "달콤한 라떼",
  "categoryId": 1,
  "imageKey": "menus/3/….jpg",
  "visible": true,
  "optionGroups": [
    {"name": "사이즈", "required": true, "options": [{"name": "R", "priceDelta": 0}, {"name": "L", "priceDelta": 500}]},
    {"name": "시럽", "required": false, "maxSelect": 1, "options": [{"name": "바닐라", "priceDelta": 300}]}
  ]
}
```

- `name`·`price`·`categoryId`는 필수. `description`·`imageKey`·`visible`(기본 `true`)·`optionGroups`는 생략할 수 있다. `visible:false`면 `HIDDEN`으로 만든다.
- 메뉴는 매장 메뉴 목록의 맨 끝에 붙고, 직원이 만드는 메뉴는 분류 하나(`categoryId`)만 연결한다(B19).
- 응답 `data`: 위 MS-12 항목 한 개. 새 메뉴는 `ACTIVE`/`HIDDEN`, `soldOut:false`.

### `PUT /api/v1/staff/stores/{storeId}/menus/{menuId}` — 메뉴 수정 (200)

본문은 생성과 같다. **무엇이 바뀌고 무엇이 그대로인지**는 앱(Gson이 `null`을 보내지 않는다)과 맞춘 규칙이다.

| 필드 | 생략하면 |
| --- | --- |
| `name`·`price` | (필수) |
| `description` | 설명을 지운다 |
| `imageKey` | **사진을 지운다**. 메뉴에 **지금 저장된 키를 그대로** 보내면 형식과 상관없이 통과(앱이 목록의 값을 되돌려 보낸다 — 업로드 형식이 아닌 시드 키 포함). 다른 키일 때만 업로드 형식·이 매장 소속을 검사한다 |
| `visible` | 공개 상태 그대로 |
| `categoryId` | 분류 그대로. 주면 그 분류 **하나로 교체**(여러 분류에 걸려 있어도 하나만 남는다) |
| `optionGroups` | 옵션 그룹 그대로. 주면 **목록 그대로 맞춘다**(아래) |

품절·정렬 순서·신메뉴/이벤트 표시는 건드리지 않는다. 삭제된 메뉴를 고치면 404·`MN001`.

**`optionGroups`를 줄 때(생성·수정 공통)** — 메뉴의 옵션 그룹을 보낸 목록(순서 포함)과 똑같이 맞춘다.

- 이름이 같은 그룹·옵션은 **행을 그대로 두고 값만** 바꾼다. 옵션 번호와 품절 상태가 유지된다. `maxSelect`를 생략하면 기존 값(옵션 수를 넘지 않게)을, 새 그룹은 1을 쓴다. `required:true`면 최소 선택 1, 아니면 0이다.
- 보낸 목록에 없는 그룹·옵션은 **제거 표시**만 한다(고객·점주 목록·주문 검증에서 사라진다). 이미 주문에 쓰인 옵션도 문제없이 제거된다.
- 제거했던 것과 같은 이름을 다시 보내면 새 행 대신 **되살려** 쓴다(같은 번호).
- 새 그룹의 종류(`option_type`)는 이름으로 정한다: `온도`→`TEMPERATURE`, `사이즈`→`SIZE`, 그 외 `EXTRA`. 기존 그룹의 종류는 바꾸지 않는다.
- `[]`를 보내면 모든 옵션 그룹을 제거한다.

### `DELETE /api/v1/staff/stores/{storeId}/menus/{menuId}` — 메뉴 삭제 (200, `data` 없음)

메뉴를 지운 것으로 표시한다(`status = DELETED`, 삭제 직전 상태를 `pre_delete_status`에 남김). 행은 주문 FK 때문에 남는다.

- 점주 목록(MS-12)·고객 메뉴 목록/상세·주문 생성·결제 확정·인기 메뉴에서 모두 사라진다. 이미 만들어진 결제 대기 주문의 결제 확정은 `MN001`로 막힌다(숨김 메뉴와 같은 동작).
- 이름 유일성은 삭제되지 않은 메뉴끼리만 지키므로 **삭제된 메뉴의 이름은 새 메뉴가 다시 쓸 수 있다.** (`HIDDEN` 메뉴는 이름을 계속 차지한다.)
- 없는 메뉴·다른 매장 메뉴·이미 삭제된 메뉴는 404·`MN001`.

#### `HIDDEN`과 `DELETED`의 차이

| | `HIDDEN`(`visible:false`) | `DELETED` |
| --- | --- | --- |
| 고객 화면·주문 | 안 보임·주문 불가 | 안 보임·주문 불가 |
| 점주 목록 | **보임**(다시 켤 수 있게) | 안 보임 |
| 이름 | 계속 차지 | 풀림 |
| 되돌리기 | `visible:true`로 수정 | 복구 API |

### `POST /api/v1/staff/stores/{storeId}/menus/{menuId}/restore` — 삭제 복구 (200)

삭제 **직전 상태**(`ACTIVE`면 공개, `HIDDEN`이었으면 숨김)로 되돌리고 메뉴 한 개를 돌려준다(옵션 그룹·번호·품절 그대로).

| 상황 | 응답 |
| --- | --- |
| 삭제된 메뉴가 아님 | 409·`MN005` |
| 삭제된 사이에 같은 이름의 메뉴가 생김 | 409·`MN003` (이름을 바꾸거나 그 메뉴를 지운 뒤 복구) |
| 없는 메뉴·다른 매장 메뉴 | 404·`MN001` |

### `POST /api/v1/staff/stores/{storeId}/option-groups` — 옵션 그룹 생성 (201)

```json
{
  "group": {"name": "시럽", "required": false, "maxSelect": 1,
            "options": [{"name": "바닐라", "priceDelta": 300}, {"name": "헤이즐넛", "priceDelta": 400}]},
  "menuIds": [11, 12]
}
```

옵션 그룹은 메뉴 소유 구조라서 **`menuIds`의 메뉴마다 복제본을 만든다**(그룹마다 추가금·품절이 따로다). 새 그룹은 각 메뉴 그룹 목록의 맨 끝에 붙는다.

- **전체 성공 아니면 전체 실패**: 메뉴 하나라도 이 매장의 삭제되지 않은 메뉴가 아니면 404·`MN001`, 이미 같은 이름의 사용 중인 그룹이 있으면 409·`MN003`이고 아무것도 만들지 않는다. `menuIds`의 중복은 한 번만 적용한다.
- 응답 `data`: `{"createdGroups": [{"menuId": 11, "optionGroupId": 31}, {"menuId": 12, "optionGroupId": 32}]}` (요청 `menuIds` 순서). 앱은 이어서 목록을 다시 받는다.

### 입력 한도 (400·`C001`, `errors[].field`에 위치)

| 항목 | 한도 | 근거 |
| --- | --- | --- |
| 메뉴 이름 | 1~50자(앞뒤 공백 제거) | DB `menu_item.name` 50. 앱 입력은 20자지만 시드 메뉴 이름이 더 길 수 있어 서버는 DB 폭까지 |
| 설명 | 255자 이하(빈 값 = 없음) | DB 255 (앱 60자) |
| 가격 | 1~999,999원 | 앱 6자리. 0원은 PortOne이 0원 결제를 거절해 받지 않는다(DB `base_price >= 0` 제약은 그대로). 이미 0원으로 저장된 메뉴는 수정할 때 가격을 올려야 한다 |
| 분류 | 생성 필수, 이 매장의 분류 | `menu_item_category` |
| `imageKey` | **새로 지정하는 키**는 `menus/{storeId}/{uuid}.{jpg|png|webp}` 형식이고 **이 매장 키**. 수정에서 그 메뉴에 저장된 키와 같으면 검사하지 않는다 | `MenuImageKeys.belongsToStore` |
| 옵션 그룹 | 메뉴당 **사용 중인 그룹 10개 이하**(제거된 그룹은 세지 않음. `POST /option-groups`도 같은 한도라 넘으면 400·`C001`, `errors[].field`=`menuIds`, 아무것도 만들지 않음), 이름 1~30자, 메뉴 안에서 이름 겹침 불가, `required` 필수 | DB `option_group.name` 30 |
| 옵션 | 그룹당 1~20개, 이름 1~30자, 그룹 안에서 겹침 불가, `priceDelta` 0~999,999 | DB `option_item` |
| `maxSelect` | 1 이상 ~ 옵션 수 이하 | DB `ck_option_group_select` |
| `menuIds` | 1~50개 | |

이름 겹침은 DB 콜레이션(`utf8mb4_0900_ai_ci`)이 대소문자를 구분하지 않으므로 같은 기준으로 본다(`R`과 `r`은 겹침).

### 오류

| 상황 | HTTP·code |
| --- | --- |
| 인증 없음/만료 | 401·C002 |
| CUSTOMER·ADMIN 등 허용되지 않은 주체/역할 | 403·C003 |
| 비활성·역할/사업자 변경·다른 사업자/미배정 매장 | 403·AUTH_004 |
| 없는 매장 | 404·ST001 |
| PIN 증명 없음·만료·폐기 | 403·PIN001 |
| 영업 중·잠시 중지 | 409·MN004 |
| 입력 오류·본문 누락/파싱 실패 | 400·C001 |
| 없는 메뉴·다른 매장 메뉴·삭제된 메뉴 | 404·MN001 |
| 같은 이름의 메뉴·옵션 그룹 | 409·MN003 |
| 삭제된 메뉴가 아님(복구) | 409·MN005 |

앱은 `C001`·`MN001`·`MN002`·`MN003`의 서버 문구를 그대로 보여 주고 `PIN001`은 증명 재요청으로 처리한다. `MN004`·`MN005`는 앱에서 일반 실패로 보인다(앱은 영업 중 편집을 자체 잠금으로 이미 막는다).

### 과거 주문 · 고객 화면에 미치는 영향

- 주문은 메뉴명·기본가·옵션명·추가금을 **주문 시점 스냅샷**(`order_line.*_snapshot`, `order_line_option.*_snapshot`)으로 가진다. 가격·이름 변경, 옵션 제거, 메뉴 삭제는 지난 주문·영수증·매출 집계에 영향이 없다.
- `order_line.menu_item_id`·`order_line_option.option_item_id`는 FK라서 행을 지울 수 없다. 그래서 삭제는 표시(`DELETED`, `deleted_at`)로만 한다.
- 변경 직후 고객 메뉴 조회·주문 생성·결제 확정이 새 가격·옵션·공개 상태를 읽는다. 영업 중에는 편집할 수 없으므로 주문이 오가는 중에 구성이 바뀌지 않는다.

### 마이그레이션 `V22__menu_edit_soft_delete.sql`

- `menu_item.status` CHECK에 `DELETED` 추가, `pre_delete_status` 컬럼 추가.
- 이름 유일 키 `uk_menu_item_store_name (store_id, name)`을 생성 컬럼 `active_name`(삭제되면 NULL) 기반 `uk_menu_item_store_active_name (store_id, active_name)`로 교체 — 삭제된 이름을 다시 쓸 수 있다.
- `option_group.deleted_at`, `option_item.deleted_at` 추가(제거 표시).
- 배포 시 기존 행은 모두 그대로 유효하다(`active_name`은 기존 `name`과 같고 `deleted_at`은 NULL).

## 오류와 주문 연동

| 상황 | HTTP·code |
| --- | --- |
| 인증 없음/만료 | 401·C002 |
| CUSTOMER·ADMIN 등 허용되지 않은 주체/역할 | 403·C003 |
| 비활성·역할/사업자 변경·다른 사업자/미배정 매장 | 403·AUTH_004 |
| 없는 매장 | 404·ST001 |
| 없는 메뉴/옵션 또는 해당 매장 소속이 아님 | 404·C004 |
| soldOut 누락/null/타입 오류·본문 누락/파싱 실패 | 400·C001 |

변경 완료 후 고객 메뉴 조회와 주문 생성·결제 확인의 기존 검증이 새 품절 상태를 읽는다.

| 주문 시점의 상태 | 기존 주문 오류 |
| --- | --- |
| 메뉴 품절 | 409·OD002 |
| 선택한 옵션 품절 | 400·OD003 |

개발용 가짜 결제 확인도 품절을 다시 검사한다. 차단된 주문에는 결제 승인·픽업번호·접수 이력이 남지 않으며, 품절 해제 후 기존 주문의 확인을 다시 시도할 수 있다.
실제 PG 결제 완료 후 접수할 수 없는 주문의 보상 환불은 PR #21의 별도 기능이다. 실제 KG이니시스·앱 통합 검증은 아직 남아 있다.

## 검증 기록

2026-11-24: Java 21·Colima MySQL 8.4·UTC에서 최신 develop 기준 독립 브랜치 전체 416건 통과(실패·오류·스킵 0). 신규 28건은 숨김 메뉴와 옵션 정렬, 계정/매장/항목 소속, 반복/동시 변경, 필수 Boolean·본문 오류, 고객 조회·신규 주문·가짜 결제 확인의 차단/해제를 포함한다. #21·#23은 이 브랜치에 포함하지 않았으므로 해당 브랜치의 테스트 수와 합산하지 않는다.

2026-12-13: B-2 메뉴 편집 API(쓰기 5개 + MS-12 확장) 추가 후 Java 21·Colima MySQL 8.4·UTC에서 `./mvnw -B test` 전체 1200건 통과(실패 0, 오류 0, 스킵 1). 신규 137건은 `StaffMenuEditIntegrationTest` 101건, `StaffOptionGroupEditIntegrationTest` 32건, `StaffMenuEditConcurrencyIntegrationTest` 4건이고, 성공·권한 없음·다른 매장 메뉴·PIN 증명 없음/만료·입력 검증 400·없는 메뉴 404·삭제→복구·삭제 메뉴의 고객 API 제외·동시 생성·OpenAPI 노출·기존 사진 키 유지·`POST /option-groups`의 그룹 10개 한도·재오픈과 편집 경합·동시 PUT의 옵션 읽기를 포함한다. `ModularityTests`와 기존 `StaffMenuIntegrationTest`(33건)도 통과했다. 변이 검사(삭제 필터 제거 → 5건 실패, PIN 증명·영업 중 검사 생략 → 10건 실패, `FOR SHARE`·옵션 잠금 읽기 제거 → 경합 테스트 3건 실패)로 테스트가 실제로 막는지 확인한 뒤 원복했다. PIN 증명 서명은 `StorePinService`를 목으로 대체해 검증했고, 실제 서명 흐름은 기존 `StorePinIntegrationTest`가 다룬다.
