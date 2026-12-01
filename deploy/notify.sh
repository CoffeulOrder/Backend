#!/bin/bash
# 운영 알림을 SNS 주제(ormo-dev-alerts)로 보낸다. 구독한 메일 주소로 간다.
#   ./notify.sh "<제목: 영문·숫자만, 100자 이내>" "<본문>"
# 제목은 SNS 제약 때문에 ASCII만 쓴다. 본문은 한글이 된다.
set -euo pipefail
REGION=ap-northeast-2
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
aws sns publish --region "$REGION" --topic-arn "arn:aws:sns:$REGION:$ACCOUNT:ormo-dev-alerts" \
  --subject "$1" --message "$2 ($(date '+%F %T %Z'), $(hostname))" >/dev/null
