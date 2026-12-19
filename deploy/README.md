# 개발 서버 운영 안내 (api.orso.it.kr)

EC2 한 대(`ORMO api`, t3.small, 서울)에 Caddy(HTTPS) · backend · MySQL 8.4를 Docker Compose로 올린다.
결제는 기본 fake 게이트웨이(`/ormo/dev/PAYMENT_GATEWAY`로 바꾼다), 데이터는 dev-seed의 가짜 값이다. 운영 서버가 아니다.

| 항목 | 값 |
|---|---|
| 주소 | https://api.orso.it.kr (문서: `/swagger-ui/index.html`, 상태: `/actuator/health`) |
| 서버 경로 | `/opt/ormo/Backend` (이 레포), 구성은 `deploy/` |
| 비밀값 | AWS Parameter Store `/ormo/dev/*`와 Secrets Manager `ormo/portone` — `deploy.sh`가 읽어 `deploy/.env`를 만든다. 커밋 금지 |
| 방화벽 | 80 · 443만 열려 있다. SSH는 닫혀 있다 |
| 백업 | S3 `ormo-db-backup-<계정ID>/dev/`, 매일 04:30 KST, 30일 보관 |

## 관리자 웹 연동 (CORS)

브라우저에서 도는 관리자 웹은 허용한 출처에서만 API를 부를 수 있다. Parameter Store `/ormo/dev/ADMIN_WEB_ALLOWED_ORIGINS`에
출처를 쉼표로 적고(예: `http://localhost:3000`) 다시 배포한다. 값이 없으면 닫혀 있다. 모바일 앱은 영향이 없다.

## 서버 접속

SSH 키가 없다. AWS Systems Manager로 들어간다(IAM 권한 필요).

```bash
aws ssm start-session --profile orso --target <인스턴스 ID>
sudo -i && cd /opt/ormo/Backend/deploy
```

## 배포

**자동**: `main`에 올라오면 GitHub Actions(`.github/workflows/ci.yml`)가 테스트를 돌리고, 통과하면 `deploy` 작업이 이 서버에서 `deploy.sh <커밋>`을 실행한다. GitHub에는 AWS 키가 없다 — OIDC로 `ormo-github-deploy` 역할을 빌려 SSM 명령만 보낸다. 실패하면 Actions 실행이 빨갛게 끝나고 서버는 직전 이미지로 돌아가 있다.

`develop`에 머지하는 것만으로는 배포되지 않는다(테스트만 돈다). 배포하려면 `develop`을 `main`으로 올린다. 두 브랜치가 갈라지지 않게 병합 커밋 없이 그대로 당긴다:

```bash
git fetch origin && git push origin origin/develop:main
```

**수동**(서버에서):

```bash
./deploy.sh            # origin/main
./deploy.sh <브랜치 또는 커밋>
```

빌드 → 교체 → `/actuator/health`가 3분 안에 UP이 아니면 직전 이미지로 자동 복귀하고 실패로 끝난다.

## 복구 절차

**1. 새 버전이 문제일 때 (서버는 뜨는데 동작이 이상하다)**

```bash
./rollback.sh          # 직전에 성공한 이미지로
./rollback.sh <태그>   # docker images ormo-backend 에서 고른 태그로
```

서버가 3분 안에 UP이 되어야 성공으로 끝난다. 성공하면 방금까지 돌던 태그가 "직전"이 되므로, 인자 없이 한 번 더 실행하면 원래 버전으로 돌아온다. 배포와 같은 잠금을 써서 자동 배포와 겹치지 않는다.

DB 스키마는 되돌아가지 않는다(Flyway는 앞으로만 간다). 옛 코드는 자기보다 새 스키마를 경고만 남기고 받아들이지만, 새 마이그레이션이 컬럼을 지웠거나 기본값 없는 필수 컬럼을 추가했다면 옛 코드의 쓰기가 실패할 수 있다. 그때는 아래 3번까지 해야 한다.

2026-12-01 실측: 스키마 V8 상태에서 V4 시절 이미지(`f2f2220`)로 롤백 → 21초 만에 UP, 다시 `f818f97`로 복귀 → 21초 만에 UP. 옛 코드로 주문·결제 쓰기까지는 해 보지 않았다.

**2. 컨테이너가 죽었을 때**

```bash
docker compose ps
docker compose logs --tail 200 backend
docker compose up -d   # 서버 재부팅 후에도 자동으로 뜬다(restart: unless-stopped)
```

**3. DB를 백업 시점으로 되돌릴 때** — 그 뒤에 쌓인 데이터는 사라진다.

```bash
aws s3 ls s3://ormo-db-backup-<계정ID>/dev/           # 되돌릴 파일 고르기
./backup.sh                                            # 지금 상태도 한 번 떠 둔다
docker compose stop backend
aws s3 cp s3://ormo-db-backup-<계정ID>/dev/<파일> /tmp/restore.sql.gz
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot -e "DROP DATABASE coffeul"'
gunzip -c /tmp/restore.sql.gz | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot'
docker compose start backend
```

**4. 서버 자체를 잃었을 때** — 새 EC2(역할 `ormo-api-ec2`, 보안 그룹 `ormo-api`)에 Docker를 깔고 이 레포를 `/opt/ormo/Backend`에 받은 뒤 `deploy.sh` → 3번의 복구 → 고정 IP를 새 서버에 다시 연결한다.

## 백업 검증

```bash
./restore-verify.sh    # 최신 백업을 임시 MySQL에 복구해 테이블별 행 수를 원본과 비교. 운영 DB는 안 건드린다
```

2026-11-11 첫 검증: 31개 테이블 복구, 행 수 전부 일치.

## 알림

SNS 주제 `ormo-dev-alerts`를 구독한 메일로 간다. 받는 사람 추가·삭제는 AWS 콘솔 SNS → 주제 → 구독에서 한다(메일의 확인 링크를 눌러야 받기 시작한다).

| 무엇을 | 어디서 잡나 | 언제 울리나 |
| --- | --- | --- |
| EC2가 죽음 | CloudWatch 경보 `ormo-api-status-check-failed` | 상태 검사가 2분 연속 실패하거나 지표가 끊김 |
| API가 응답 안 함 | `healthcheck.sh` (cron 5분) | `https://api.orso.it.kr/actuator/health` 2번 연속 실패 |
| 백업 실패 | `backup.sh` | 덤프·업로드가 실패한 즉시 |
| 백업이 아예 안 돎 | `healthcheck.sh` | 마지막 성공이 26시간보다 오래됨 |
| 디스크 부족 | `healthcheck.sh` | `/` 사용률 85% 초과 |

같은 장애로 반복해서 울리지 않는다. 장애가 시작될 때 한 번, 복구될 때 한 번 온다. 서버에 한 번만 설치한다:

```bash
echo '*/5 * * * * root /opt/ormo/Backend/deploy/healthcheck.sh >> /var/log/ormo-health.log 2>&1' | sudo tee /etc/cron.d/ormo-health
```

## 푸시 알림 설정

값을 Parameter Store에 넣고 다시 배포하면 켜진다. 없으면 발송하지 않고 서버는 그대로 뜬다.

**고객 Android(FCM)** — 구글 서비스 계정 키를 쓰지 않는다. EC2 역할(`ormo-api-ec2`)로 구글에 인증한다(Workload Identity Federation).

| Parameter Store | 값 |
|---|---|
| `/ormo/dev/FCM_PROJECT_ID` | Firebase 프로젝트 ID |
| `/ormo/dev/GOOGLE_CREDENTIAL_CONFIG` | 구글이 내려준 자격 증명 설정 JSON(`"type": "external_account"`). 비밀값이 없다 |

구글 쪽에서 먼저 할 일(Firebase 프로젝트 권한자):

1. Workload Identity 풀과 AWS 공급자를 만든다(AWS 계정 ID 지정).
2. `ormo-api-ec2` 역할만 허용하고, FCM 발송 권한(`cloudmessaging.messages.create`)이 있는 서비스 계정을 빌려 쓸 수 있게 한다.
3. 자격 증명 설정 파일을 내려받는다. 서버가 IMDSv2만 받으므로 IMDSv2용으로 만든다(`gcloud iam workload-identity-pools create-cred-config … --aws --enable-imdsv2`).

`deploy.sh`는 이 JSON을 `deploy/google/credentials.json`에 쓰고 컨테이너의 `GOOGLE_APPLICATION_CREDENTIALS`로 연결한다. 서비스 계정 키(`private_key`가 든 JSON)를 넣으면 받지 않고 경고만 남긴다.

**고객 iOS(APNs)**

| Parameter Store | 값 |
|---|---|
| `/ormo/dev/APNS_ENABLED` | `true`면 켠다 |
| `/ormo/dev/APNS_KEY_ID` · `APNS_TEAM_ID` | Apple 개발자 계정의 키 ID · 팀 ID |
| `/ormo/dev/APNS_TOPIC` | 앱 번들 ID |
| `/ormo/dev/APNS_PRIVATE_KEY` | `.p8` 파일 내용 그대로. **SecureString**으로 넣는다 |

네 값 중 하나라도 비거나 키가 올바른 `.p8`(P-256)이 아니면 `APNS_ENABLED=true`여도 끈 채로 올리고 배포 로그에 경고를 남긴다. 잘못된 값으로 서버가 뜨지 못하면 자동 복구도 같은 설정을 쓰기 때문이다. `True`처럼 대문자로 넣어도 켜진 것으로 본다.

## 로그와 접속기록

개인정보 처리방침 제9조(접속기록 보관·점검)에 맞춘 구성이다.

| 무엇 | 어디에 | 보관 |
| --- | --- | --- |
| API 접속기록(시각 · IP · 경로 · 응답 코드) | CloudWatch 로그 그룹 `/ormo/dev/access` | 1년 |
| 애플리케이션 로그 | CloudWatch 로그 그룹 `/ormo/dev/backend` | 90일 |
| AWS 콘솔 · CLI · SSM 작업 기록 | CloudTrail `ormo-management` → S3 `ormo-cloudtrail-221027285520` | 1년 |

- 접속기록에는 요청·응답 헤더를 넣지 않는다. 토큰과 PIN 증명이 로그에 남지 않게 하려는 것이다. 그래서 User-Agent도 없다.
- 서버에서 `docker compose logs`는 그대로 된다(최근 분량만). 오래된 것은 CloudWatch에서 본다.
- 로그 그룹은 미리 만들어져 있어야 한다. 없으면 caddy · backend 컨테이너가 뜨지 않는다. 새 환경을 만들 때는 그룹과 EC2 역할의 `ormo-api-logs` 정책을 먼저 만든다.
- 보관 기간을 바꾸려면 `aws logs put-retention-policy --log-group-name /ormo/dev/access --retention-in-days <일수>`.

## 가짜 데이터 다시 넣기

```bash
docker compose --profile seed run --rm dev-seed
```
