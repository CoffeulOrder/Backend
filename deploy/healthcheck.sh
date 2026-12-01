#!/bin/bash
# 5분마다 cron으로 돈다. 상태가 바뀔 때만 알림을 보낸다(같은 장애로 계속 울리지 않는다).
#   서버 응답: 바깥 주소로 /actuator/health 를 부른다 — Caddy·인증서·백엔드를 한 번에 본다.
#              두 번 연속 실패해야 장애로 본다(배포 중 재시작은 1분 안쪽이라 걸리지 않는다).
#   백업:      마지막 성공이 26시간보다 오래되면 알린다(backup.sh 가 실패 없이 아예 안 돈 경우).
#   디스크:    / 사용률이 85%를 넘으면 알린다.
# EC2 자체가 죽은 경우는 이 스크립트도 못 돌기 때문에 CloudWatch 경보(ormo-api-status-check-failed)가 맡는다.
set -uo pipefail
cd "$(dirname "$0")"
URL=https://api.orso.it.kr/actuator/health
STATE=.health  # 파일 하나에 "항목=값" 을 남긴다
get() { grep -s "^$1=" "$STATE" | cut -d= -f2 || true; }
put() { { grep -sv "^$1=" "$STATE" || true; echo "$1=$2"; } > "$STATE.tmp" && mv "$STATE.tmp" "$STATE"; }
# 조건이 참이면 장애, 거짓이면 정상. 직전 상태와 다를 때만 알림을 보내고, 보낸 뒤에만 상태를 바꾼다.
report() { # report <항목> <down|ok> <장애 제목> <장애 본문> <복구 제목>
  [ "$(get "$1")" = "$2" ] && return 0
  if [ "$2" = down ]; then ./notify.sh "$3" "$4" && put "$1" down
  else { [ -z "$(get "$1")" ] || ./notify.sh "$5" "정상으로 돌아왔다."; } && put "$1" ok; fi
}

if curl -fsS -m 10 "$URL" 2>/dev/null | grep -q '"status":"UP"'; then
  put fails 0
  report api ok "" "" "[ORMO dev] API recovered"
else
  FAILS=$(get fails); FAILS=$(( ${FAILS:-0} + 1 )); put fails "$FAILS"
  [ "$FAILS" -ge 2 ] && report api down "[ORMO dev] API DOWN" "$URL 이 $FAILS번 연속 응답하지 않는다. docker compose ps · docker compose logs --tail 200 backend 를 본다."
fi

if [ -f .last-backup-ok ]; then
  AGE=$(( $(date -u +%s) - $(cat .last-backup-ok) ))
  if [ "$AGE" -gt 93600 ]; then report backup down "[ORMO dev] DB backup MISSING" "마지막으로 성공한 DB 백업이 $((AGE / 3600))시간 전이다. cron(/etc/cron.d/ormo-backup)과 /var/log/ormo-backup.log 를 본다."
  else report backup ok "" "" "[ORMO dev] DB backup recovered"; fi
fi

USED=$(df --output=pcent / | tail -1 | tr -dc 0-9)
if [ "$USED" -gt 85 ]; then report disk down "[ORMO dev] disk ${USED}% used" "/ 사용률이 ${USED}%다. docker builder prune · 안 쓰는 ormo-backend 이미지 정리를 한다."
else report disk ok "" "" "[ORMO dev] disk recovered"; fi
exit 0
