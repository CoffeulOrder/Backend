#!/bin/bash
# 직전에 성공한 이미지로 되돌린다. DB 스키마는 되돌리지 않는다(Flyway는 앞으로만 간다).
#   sudo /opt/ormo/Backend/deploy/rollback.sh [image-tag]
# 서버가 3분 안에 UP이 되어야 성공으로 끝난다. 성공하면 방금까지 돌던 태그가 "직전"이 되므로,
# 인자 없이 한 번 더 실행하면 원래 버전으로 돌아온다.
set -euo pipefail
cd "$(dirname "$0")"
# 배포와 겹치지 않게 같은 잠금을 쓴다.
exec 9>/var/lock/ormo-deploy.lock
flock -w 900 9 || { echo "[rollback] 배포가 15분 넘게 끝나지 않았다." >&2; exit 1; }
CUR=$(cat .current-tag 2>/dev/null || echo "")
TAG="${1:-$(cat .previous-tag)}"
docker image inspect "ormo-backend:$TAG" >/dev/null
sed -i "s/^IMAGE_TAG=.*/IMAGE_TAG=$TAG/" .env
docker compose up -d --no-build
for i in $(seq 1 60); do
  if docker compose exec -T caddy wget -qO- http://backend:8080/actuator/health 2>/dev/null | grep -q '"status":"UP"'; then
    echo "$TAG" > .current-tag
    if [ -n "$CUR" ] && [ "$CUR" != "$TAG" ]; then echo "$CUR" > .previous-tag; fi
    echo "[rollback] ormo-backend:$TAG 로 되돌렸다."
    exit 0
  fi
  sleep 3
done
echo "[rollback] 실패: ormo-backend:$TAG 가 3분 안에 안 떴다. 지금 서버는 내려가 있다." >&2
docker compose logs --tail 80 backend >&2 || true
exit 1
