#!/bin/bash
# 개발 서버에서 실행: 지정한 브랜치(기본 main)를 받아 빌드하고 교체한다.
#   sudo /opt/ormo/Backend/deploy/deploy.sh [git-ref]
# 실패하면 직전 이미지로 되돌린다. 수동 복구는 rollback.sh.
set -euo pipefail

# 스크립트 전체를 함수로 읽어 둔 뒤 실행한다 — 배포 도중 git checkout이 이 파일을 바꿔도 안전하다.
main() {
  # 두 배포가 겹치지 않게 잠근다(자동 배포와 수동 배포가 동시에 도는 경우).
  exec 9>/var/lock/ormo-deploy.lock
  flock -w 900 9 || { echo "[deploy] 다른 배포가 15분 넘게 끝나지 않았다." >&2; exit 1; }
  REF="${1:-main}"
  cd "$(dirname "$0")"
  REGION=ap-northeast-2
  # 없어도 되는 값: Parameter Store에 없으면 기본값을 쓴다.
  opt() { aws ssm get-parameter --region "$REGION" --with-decryption --name "/ormo/dev/$1" --query Parameter.Value --output text 2>/dev/null || echo "$2"; }
  # 포트원 키는 Secrets Manager의 ormo/portone(JSON)에 있다. 거기에 없으면 Parameter Store(/ormo/dev/*)를 본다.
  PORTONE_JSON=$(aws secretsmanager get-secret-value --region "$REGION" --secret-id ormo/portone --query SecretString --output text 2>/dev/null || echo '{}')
  portone() { v=$(printf '%s' "$PORTONE_JSON" | python3 -c 'import sys,json; print(json.load(sys.stdin).get(sys.argv[1],""))' "$1" 2>/dev/null || true); [ -n "$v" ] && echo "$v" || opt "$1" ""; }
  param() { aws ssm get-parameter --region "$REGION" --with-decryption --name "/ormo/dev/$1" --query Parameter.Value --output text; }

  git fetch --quiet origin
  TARGET=$(git rev-parse --verify --quiet "origin/$REF^{commit}" || git rev-parse --verify --quiet "$REF^{commit}") \
    || { echo "[deploy] 브랜치나 커밋을 찾을 수 없다: $REF" >&2; exit 1; }
  # deploy/가 레포에 들어오기 전의 옛 커밋으로 가면 이 폴더의 파일이 사라진다. 옛 버전은 rollback.sh로 되돌린다.
  if git ls-files --error-unmatch docker-compose.yml >/dev/null 2>&1 && ! git cat-file -e "$TARGET:deploy/docker-compose.yml" 2>/dev/null; then
    echo "[deploy] $REF 에는 deploy/ 가 없다. 옛 버전은 ./rollback.sh <태그> 로 되돌려라." >&2; exit 1
  fi
  RUNNING_SUM=$(sha256sum "$0" | cut -d' ' -f1)
  git checkout --quiet --force --detach "$TARGET"
  # 이 스크립트 자체가 바뀐 커밋이면 새 스크립트로 다시 시작한다. 안 그러면 이미 읽어 둔 옛 내용이 끝까지 돌아서,
  # 새로 추가한 설정(.env 줄)이 다음 배포 때에야 반영된다. 한 번만 다시 시작한다(무한 반복 방지).
  if [ "${ORMO_DEPLOY_RESTARTED:-}" != 1 ] && [ "$(sha256sum "$0" | cut -d' ' -f1)" != "$RUNNING_SUM" ]; then
    echo "[deploy] 배포 스크립트가 바뀌었다. 새 스크립트로 다시 시작한다."
    exec 9>&-
    ORMO_DEPLOY_RESTARTED=1 exec "$0" "$TARGET"
  fi
  SHA=$(git rev-parse --short HEAD)
  PREV=$(cat .current-tag 2>/dev/null || echo "")

  # 고객 Android 푸시(FCM): 키 파일 없이 EC2 역할로 구글에 인증한다(Workload Identity Federation).
  # /ormo/dev/GOOGLE_CREDENTIAL_CONFIG 에 구글이 내려준 자격 증명 설정(JSON, 비밀값 없음)을 넣으면 컨테이너에 연결한다.
  # 서비스 계정 키(private_key가 든 JSON)는 받지 않는다.
  mkdir -p google && chmod 755 google
  rm -f google/credentials.json
  GOOGLE_CREDENTIALS_PATH=""
  GOOGLE_CONFIG=$(opt GOOGLE_CREDENTIAL_CONFIG "")
  if [ -n "$GOOGLE_CONFIG" ]; then
    if printf '%s' "$GOOGLE_CONFIG" | python3 -c 'import sys,json; c=json.load(sys.stdin); sys.exit(0 if c.get("type")=="external_account" and "private_key" not in c else 1)' 2>/dev/null; then
      printf '%s' "$GOOGLE_CONFIG" > google/credentials.json && chmod 644 google/credentials.json
      GOOGLE_CREDENTIALS_PATH=/etc/google/credentials.json
    else
      echo "[deploy] GOOGLE_CREDENTIAL_CONFIG 가 external_account 설정이 아니다. 구글 인증 없이 올린다(FCM 발송 안 됨)." >&2
    fi
  fi
  # iOS 푸시(APNs): 네 값이 다 있을 때만 켠다. 하나라도 비면 서버가 뜨지 못하므로 끈 채로 올린다.
  APNS_KEY_ID=$(opt APNS_KEY_ID "")
  APNS_TEAM_ID=$(opt APNS_TEAM_ID "")
  APNS_TOPIC=$(opt APNS_TOPIC "")
  # .p8 내용 그대로 넣어도 된다 — 머리말 줄과 줄바꿈을 떼고 한 줄로 만든다.
  APNS_PRIVATE_KEY=$(opt APNS_PRIVATE_KEY "" | sed '/-----/d' | tr -d ' \t\r\n')
  # 서버는 True · TRUE도 켜진 것으로 본다. 소문자로 맞춰서 검사하고, true가 아니면 끈다.
  APNS_ENABLED=$(opt APNS_ENABLED false | tr '[:upper:]' '[:lower:]' | tr -d ' \t\r\n')
  [ "$APNS_ENABLED" = true ] || APNS_ENABLED=false
  if [ "$APNS_ENABLED" = true ] && { [ -z "$APNS_KEY_ID" ] || [ -z "$APNS_TEAM_ID" ] || [ -z "$APNS_TOPIC" ] || [ -z "$APNS_PRIVATE_KEY" ]; }; then
    echo "[deploy] APNS_ENABLED=true 인데 APNS_KEY_ID · APNS_TEAM_ID · APNS_TOPIC · APNS_PRIVATE_KEY 중 빈 값이 있다. APNs를 끈 채로 올린다." >&2
    APNS_ENABLED=false
  fi
  # 잘린 키나 다른 종류의 키(RSA 등)면 서버가 뜨지 못한다. 자동 복구도 같은 .env를 쓰므로 여기서 걸러 낸다.
  if [ "$APNS_ENABLED" = true ]; then
    KEY_INFO=$(printf '%s' "$APNS_PRIVATE_KEY" | base64 -d 2>/dev/null | openssl pkey -inform DER -text -noout 2>/dev/null || true)
    if [[ "$KEY_INFO" != *prime256v1* ]]; then
      echo "[deploy] APNS_PRIVATE_KEY 가 올바른 .p8 키가 아니다. APNs를 끈 채로 올린다." >&2
      APNS_ENABLED=false
    fi
  fi

  umask 077
  cat > .env <<ENV
IMAGE_TAG=$SHA
DB_PASSWORD=$(param DB_PASSWORD)
DB_ROOT_PASSWORD=$(param DB_ROOT_PASSWORD)
JWT_SECRET=$(param JWT_SECRET)
MAIL_PROVIDER=$(opt MAIL_PROVIDER log)
FILE_STORAGE=$(opt FILE_STORAGE local)
FILE_BUCKET=$(opt FILE_BUCKET "")
CDN_BASE_URL=$(opt CDN_BASE_URL "")
ADMIN_WEB_ALLOWED_ORIGINS=$(opt ADMIN_WEB_ALLOWED_ORIGINS "")
PAYMENT_GATEWAY=$(opt PAYMENT_GATEWAY fake)
PORTONE_API_SECRET=$(portone PORTONE_API_SECRET)
PORTONE_WEBHOOK_SECRET=$(portone PORTONE_WEBHOOK_SECRET)
PORTONE_WEBHOOK_ENABLED=$(opt PORTONE_WEBHOOK_ENABLED false)
APP_REVIEW_ENABLED=$(opt APP_REVIEW_ENABLED false)
APP_REVIEW_PORTONE_STORE_ID=$(opt APP_REVIEW_PORTONE_STORE_ID "")
APP_REVIEW_PORTONE_CHANNEL_KEY=$(opt APP_REVIEW_PORTONE_CHANNEL_KEY "")
APP_REVIEW_PORTONE_PROOF_PAYMENT_ID=$(opt APP_REVIEW_PORTONE_PROOF_PAYMENT_ID "")
FCM_PROJECT_ID=$(opt FCM_PROJECT_ID "")
GOOGLE_APPLICATION_CREDENTIALS=$GOOGLE_CREDENTIALS_PATH
APNS_ENABLED=$APNS_ENABLED
APNS_KEY_ID=$APNS_KEY_ID
APNS_TEAM_ID=$APNS_TEAM_ID
APNS_TOPIC=$APNS_TOPIC
APNS_PRIVATE_KEY=$APNS_PRIVATE_KEY
APP_MAINTENANCE_ACTIVE=$(opt APP_MAINTENANCE_ACTIVE false)
APP_MAINTENANCE_MESSAGE='$(opt APP_MAINTENANCE_MESSAGE "" | tr -d "'")'
APP_MAINTENANCE_ENDS_AT=$(opt APP_MAINTENANCE_ENDS_AT "")
APP_MIN_VERSION_CUSTOMER_ANDROID=$(opt APP_MIN_VERSION_CUSTOMER_ANDROID "")
APP_MIN_VERSION_CUSTOMER_IOS=$(opt APP_MIN_VERSION_CUSTOMER_IOS "")
APP_MIN_VERSION_STAFF_ANDROID=$(opt APP_MIN_VERSION_STAFF_ANDROID "")
APP_MIN_VERSION_STAFF_IOS=$(opt APP_MIN_VERSION_STAFF_IOS "")
ENV

  echo "[deploy] $REF ($SHA) 빌드"
  docker compose build backend
  docker compose up -d

  echo "[deploy] 상태 확인"
  for i in $(seq 1 60); do
    if docker compose exec -T caddy wget -qO- http://backend:8080/actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
      echo "$SHA" > .current-tag
      [ -n "$PREV" ] && [ "$PREV" != "$SHA" ] && echo "$PREV" > .previous-tag
      echo "[deploy] 성공: $SHA"
      docker image prune -f >/dev/null
      exit 0
    fi
    sleep 3
  done

  echo "[deploy] 실패: 서버가 3분 안에 안 떴다." >&2
  docker compose logs --tail 80 backend >&2 || true
  if [ -n "$PREV" ]; then
    echo "[deploy] 직전 이미지($PREV)로 되돌린다." >&2
    sed -i "s/^IMAGE_TAG=.*/IMAGE_TAG=$PREV/" .env
    docker compose up -d --no-build
  fi
  exit 1
}
main "$@"
