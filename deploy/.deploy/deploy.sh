#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

# ===== 설정 =====
AWS_REGION="ap-northeast-2"
# nginx 가 실제로 읽는 파일. sites-available 을 고치면 sites-enabled 가 symlink 가 아닐 때(sed -i 가 끊는다) 전환이 안 먹는다.
# 2026-11-21 에 그렇게 해서 배포 뒤 옛 포트로 502 가 났다. 그래서 sed 는 --follow-symlinks 로 링크 대상을 고친다
NGINX_CONF_PATH="/etc/nginx/sites-enabled/default"

# .env에서 변수 로드
if [ -f .env ]; then
  export $(grep -v '^#' .env | xargs)
fi

# 필수 변수 체크
: "${ECR_REGISTRY:?ECR_REGISTRY is required}"
: "${ECR_REPOSITORY:?ECR_REPOSITORY is required}"
: "${IMAGE_TAG:?IMAGE_TAG is required}"

ERR_MSG=''
trap 'echo "[ERROR] ${ERR_MSG:-Unknown error}"; exit 1' ERR

# docker compose(v2)만 사용하도록 강제 체크
if ! sudo docker compose version >/dev/null 2>&1; then
  ERR_MSG="docker compose(v2) is not available"
  false
fi

# =====================================================
# 1) 현재 Nginx가 바라보는 포트 기준으로 blue/green 결정
#    (set $app_port 기준)
# =====================================================
CURRENT_PORT=$(sudo awk '/set \$app_port/ {gsub(";", "", $3); print $3}' "${NGINX_CONF_PATH}" | tail -n1)

if [ "${CURRENT_PORT}" = "8080" ]; then
  RUN_TARGET="maru-green"
  STOP_TARGET="maru-blue"
  BEFORE_PORT="8080"
  AFTER_PORT="8081"
else
  RUN_TARGET="maru-blue"
  STOP_TARGET="maru-green"
  BEFORE_PORT="8081"
  AFTER_PORT="8080"
fi

PROJECT="${RUN_TARGET}"
COMPOSE_FILE="${RUN_TARGET}-deploy.yml"

echo "[INFO] RUN_TARGET=${RUN_TARGET}, STOP_TARGET=${STOP_TARGET}"
echo "[INFO] PROJECT=${PROJECT}, COMPOSE_FILE=${COMPOSE_FILE}"
echo "[INFO] Nginx upstream switch: ${BEFORE_PORT} -> ${AFTER_PORT}"

# =====================================================
# 2) ECR 로그인
# =====================================================
echo "[INFO] Logging into ECR..."
aws ecr get-login-password --region "${AWS_REGION}" \
  | sudo docker login --username AWS --password-stdin "${ECR_REGISTRY}" \
  || { ERR_MSG='ECR login failed'; false; }

# =====================================================
# 3) 새 이미지 pull (앱 서비스만)
# =====================================================
echo "[INFO] Pulling image for service: ${RUN_TARGET}"
sudo docker compose -p "${PROJECT}" -f "${COMPOSE_FILE}" pull "${RUN_TARGET}" \
  || { ERR_MSG='Failed to pull docker image'; false; }

# =====================================================
# 4) 컨테이너 기동 (앱 서비스만 + orphan 정리)
# =====================================================
echo "[INFO] Starting ${RUN_TARGET} with ${COMPOSE_FILE}"
sudo IMAGE_TAG="${IMAGE_TAG}" docker compose -p "${PROJECT}" -f "${COMPOSE_FILE}" up -d --remove-orphans "${RUN_TARGET}" \
  || { ERR_MSG='Failed to start container'; false; }

# =====================================================
# 5) 새 컨테이너 ID 획득
# =====================================================
NEW_ID=$(sudo docker compose -p "${PROJECT}" -f "${COMPOSE_FILE}" ps -q "${RUN_TARGET}" | head -n1)
if [ -z "${NEW_ID}" ]; then
  ERR_MSG="New container id not found for ${RUN_TARGET}"
  false
fi

# =====================================================
# 6) HEALTHCHECK 대기
# =====================================================
echo "[INFO] Waiting healthcheck for ${RUN_TARGET} (container: ${NEW_ID})"
ATTEMPTS=60
SLEEP_SEC=2
STATUS="starting"

for (( i=1; i<=ATTEMPTS; i++ )); do
  STATUS=$(sudo docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}nohealth{{end}}' "${NEW_ID}" 2>/dev/null || echo "starting")
  echo "  - Health status: ${STATUS} (${i}/${ATTEMPTS})"

  if [ "${STATUS}" = "healthy" ] || [ "${STATUS}" = "nohealth" ]; then
    break
  fi

  if [ "${STATUS}" = "unhealthy" ]; then
    ERR_MSG="Healthcheck UNHEALTHY for ${RUN_TARGET}"
    sudo docker stop "${NEW_ID}" || true
    sudo docker rm "${NEW_ID}" || true
    false
  fi

  sleep "${SLEEP_SEC}"
done

if [ "${STATUS}" != "healthy" ] && [ "${STATUS}" != "nohealth" ]; then
  ERR_MSG="Healthcheck TIMEOUT for ${RUN_TARGET}"
  sudo docker stop "${NEW_ID}" || true
  sudo docker rm "${NEW_ID}" || true
  false
fi

echo "[INFO] Healthcheck passed for ${RUN_TARGET} (status=${STATUS})"

# =====================================================
# 7) Nginx 업스트림 전환 (set $app_port 한 줄만 변경)
#    ★ set -u 대응 완료 버전 ★
# =====================================================
echo "[INFO] Switching Nginx upstream: ${BEFORE_PORT} -> ${AFTER_PORT}"

sudo sed -i --follow-symlinks 's|set \$app_port '"${BEFORE_PORT}"';|set \$app_port '"${AFTER_PORT}"';|' "${NGINX_CONF_PATH}" \
  || { ERR_MSG='Failed to update Nginx config'; false; }

sudo nginx -t || { ERR_MSG='Nginx syntax error'; false; }
sudo systemctl reload nginx || { ERR_MSG='Nginx reload failed'; false; }

echo "[INFO] Nginx switched successfully!"

# =====================================================
# 8) 전환 후 로컬 헬스 체크
# =====================================================
echo "[INFO] Verifying post-switch (local): http://127.0.0.1:${AFTER_PORT}/actuator/health"

if ! curl -fsSL "http://127.0.0.1:${AFTER_PORT}/actuator/health" | grep -q '"status":"UP"'; then
  echo "[WARN] Post-switch health FAILED. Rolling back..."

  sudo sed -i --follow-symlinks 's|set \$app_port '"${AFTER_PORT}"';|set \$app_port '"${BEFORE_PORT}"';|' "${NGINX_CONF_PATH}" || true
  sudo nginx -t || true
  sudo systemctl reload nginx || true

  sudo docker stop "${NEW_ID}" || true
  sudo docker rm "${NEW_ID}" || true

  ERR_MSG="Post-switch health failed → Rolled back to ${STOP_TARGET}"
  false
fi

# =====================================================
# 9) 구버전 컨테이너 종료
# =====================================================
STOP_PROJECT="${STOP_TARGET}"
STOP_COMPOSE_FILE="${STOP_TARGET}-deploy.yml"

echo "[INFO] Stopping old ${STOP_TARGET}"
OLD_ID=$(sudo docker compose -p "${STOP_PROJECT}" -f "${STOP_COMPOSE_FILE}" ps -q "${STOP_TARGET}" 2>/dev/null | head -n1 || true)
if [ -n "${OLD_ID}" ]; then
  sudo docker stop "${OLD_ID}" || true
  sudo docker rm "${OLD_ID}" || true
fi

# =====================================================
# 10) 이미지 청소(선택)
# =====================================================
sudo docker image prune -af || true

echo "[INFO] Deployment success. Now serving: ${RUN_TARGET} (${IMAGE_TAG})"
exit 0
