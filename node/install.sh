#!/usr/bin/env bash
set -euo pipefail

IMAGE="${IRIS_NODE_IMAGE:-ghcr.io/makriq-fun/iris-node:latest}"
INSTALL_DIR="${IRIS_NODE_DIR:-/opt/iris-node}"
BIN_PATH="${IRIS_NODE_BIN:-/usr/local/bin/iris-node}"
NONINTERACTIVE="${IRIS_NONINTERACTIVE:-0}"

echo "=========================================="
echo "  Iris Node — установка и настройка"
echo "=========================================="
echo

if [ "$(id -u)" -ne 0 ]; then
  echo "Запустите скрипт от root (например: sudo bash install.sh)"
  exit 1
fi

if ! command -v docker >/dev/null 2>&1; then
  echo "Docker не найден. Устанавливаем Docker..."
  curl -fsSL https://get.docker.com | sh
  systemctl enable --now docker >/dev/null 2>&1 || true
fi

if ! docker compose version >/dev/null 2>&1; then
  echo "Не найден плагин 'docker compose'. Установите docker-compose-plugin и повторите."
  exit 1
fi

DETECTED_IP="$(curl -4 -fsS --max-time 4 https://api.ipify.org 2>/dev/null || hostname -I | awk '{print $1}')"
DEFAULT_HOST="${DETECTED_IP:-127.0.0.1}"

prompt_val() {
  local var_name="$1"
  local prompt_text="$2"
  local default_val="$3"
  local current="${!var_name:-}"
  if [ -n "$current" ]; then
    printf '%s' "$current"
    return
  fi
  if [ "$NONINTERACTIVE" = "1" ]; then
    printf '%s' "$default_val"
    return
  fi
  local input=""
  read -r -p "$prompt_text [$default_val]: " input
  printf '%s' "${input:-$default_val}"
}

LISTEN_PORT="$(prompt_val IRIS_PORT "Порт сервера" "8443")"

USE_TLS_RAW="$(prompt_val IRIS_TLS "Включить встроенный авто-TLS (рекомендуется для VPS по IP) (Y/n)" "Y")"
if [[ "$USE_TLS_RAW" =~ ^([Nn]|false|0)$ ]]; then
  TLS_ENABLED="false"
  DEFAULT_SCHEME="http"
else
  TLS_ENABLED="true"
  DEFAULT_SCHEME="https"
fi

PUBLIC_HOST="$(prompt_val IRIS_PUBLIC_HOST "Внешний IP или домен сервера" "$DEFAULT_HOST")"

if [ -n "${IRIS_PUBLIC_URL:-}" ]; then
  PUBLIC_URL="$IRIS_PUBLIC_URL"
elif [ "$LISTEN_PORT" = "443" ] && [ "$DEFAULT_SCHEME" = "https" ]; then
  PUBLIC_URL="https://${PUBLIC_HOST}"
else
  PUBLIC_URL="${DEFAULT_SCHEME}://${PUBLIC_HOST}:${LISTEN_PORT}"
fi

if [ "$NONINTERACTIVE" != "1" ]; then
  echo
  echo "--- Аккаунт iCSee (рекомендуется отдельный аккаунт с расшаренными камерами) ---"
fi

ICSEE_LOGIN="${IRIS_ICSEE_LOGIN:-}"
if [ -z "$ICSEE_LOGIN" ] && [ "$NONINTERACTIVE" != "1" ]; then
  read -r -p "Логин iCSee (email/телефон): " ICSEE_LOGIN
fi

ICSEE_PASSWORD="${IRIS_ICSEE_PASSWORD:-}"
if [ -z "$ICSEE_PASSWORD" ] && [ "$NONINTERACTIVE" != "1" ]; then
  read -r -s -p "Пароль iCSee: " ICSEE_PASSWORD
  echo
fi

ICSEE_REGION="$(prompt_val IRIS_ICSEE_REGION "Регион (auto / ru / eu / as / na / sa)" "auto")"

if [ -n "${IRIS_MODE:-}" ]; then
  REC_MODE="$IRIS_MODE"
  KEEP_ALIVE="${IRIS_KEEP_ALIVE:-true}"
else
  if [ "$NONINTERACTIVE" != "1" ]; then
    echo
    echo "--- Режим записи ---"
    echo "  1) HD только при движении — Вариант А (RAM pre-buffer, начало движения не теряется, мгновенный Live)"
    echo "  2) HD только при движении — Вариант Б (подключение по тревоге, минимальный трафик)"
    echo "  3) Постоянная запись в SD + переключение на HD по тревоге"
    echo "  4) Непрерывная запись 24/7"
    echo "  5) Синхронизация с SD-карты камеры"
    read -r -p "Выберите режим [1]: " MODE_CHOICE
    MODE_CHOICE="${MODE_CHOICE:-1}"
  else
    MODE_CHOICE="3"
  fi

  REC_MODE="motion"
  KEEP_ALIVE="true"
  case "$MODE_CHOICE" in
    1) REC_MODE="motion"; KEEP_ALIVE="true" ;;
    2) REC_MODE="motion"; KEEP_ALIVE="false" ;;
    3) REC_MODE="sd_continuous_hd_motion"; KEEP_ALIVE="true" ;;
    4) REC_MODE="continuous"; KEEP_ALIVE="true" ;;
    5) REC_MODE="sd_sync"; KEEP_ALIVE="false" ;;
    *) REC_MODE="motion"; KEEP_ALIVE="true" ;;
  esac
fi

REC_QUALITY="$(prompt_val IRIS_QUALITY "Качество записи (HD / SD)" "HD")"
MAX_GB="$(prompt_val IRIS_MAX_GB "Лимит хранилища в ГБ" "40")"
RETENTION_DAYS="$(prompt_val IRIS_RETENTION_DAYS "Хранить записи не дольше (дней)" "14")"
FIRST_USER="$(prompt_val IRIS_FIRST_USER "Имя первого доступа (устройства)" "owner")"

mkdir -p "$INSTALL_DIR/data"

json_escape() {
  printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g'
}

cat > "$INSTALL_DIR/config.json" <<EOF
{
  "listenHost": "0.0.0.0",
  "listenPort": ${LISTEN_PORT},
  "publicUrl": "$(json_escape "$PUBLIC_URL")",
  "tls": {
    "enabled": ${TLS_ENABLED},
    "keystorePath": "/data/tls/node.p12",
    "keystorePassword": "iris-node-tls",
    "sanHosts": ["$(json_escape "$PUBLIC_HOST")"]
  },
  "icsee": {
    "login": "$(json_escape "$ICSEE_LOGIN")",
    "password": "$(json_escape "$ICSEE_PASSWORD")",
    "region": "$(json_escape "$ICSEE_REGION")"
  },
  "storage": {
    "dir": "/data",
    "maxGb": ${MAX_GB},
    "retentionDays": ${RETENTION_DAYS},
    "segmentMinutes": 5,
    "ffmpegBin": "ffmpeg"
  },
  "recording": {
    "mode": "${REC_MODE}",
    "quality": "${REC_QUALITY}",
    "syncEvents": true,
    "eventPollIntervalSeconds": 5,
    "sdSyncIntervalMinutes": 10,
    "motion": {
      "eventKinds": [
        "HUMAN",
        "MOTION",
        "VEHICLE",
        "DOORBELL",
        "PET",
        "LINE_CROSS",
        "AREA_INTRUSION",
        "FACE"
      ],
      "preBufferSeconds": 12,
      "postBufferSeconds": 20,
      "keepStreamAlive": ${KEEP_ALIVE},
      "maxClipSeconds": 300
    },
    "cameras": [],
    "overrides": {}
  }
}
EOF
chmod 600 "$INSTALL_DIR/config.json"

DETECTED_TZ="UTC"
if [ -f /etc/timezone ]; then
  DETECTED_TZ="$(cat /etc/timezone)"
elif [ -L /etc/localtime ]; then
  DETECTED_TZ="$(readlink -f /etc/localtime | sed 's|.*/zoneinfo/||')"
fi

cat > "$INSTALL_DIR/docker-compose.yml" <<EOF
services:
  iris-node:
    image: ${IMAGE}
    container_name: iris-node
    restart: unless-stopped
    ports:
      - "${LISTEN_PORT}:${LISTEN_PORT}"
    environment:
      - TZ=${DETECTED_TZ}
      - IRIS_CONFIG=/config/config.json
    volumes:
      - ./config.json:/config/config.json:ro
      - ./data:/data
EOF

mkdir -p "$(dirname "$BIN_PATH")"
cat > "$BIN_PATH" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail

INSTALL_DIR="${IRIS_NODE_DIR:-/opt/iris-node}"
CONTAINER="iris-node"

cmd="${1:-help}"
shift || true

TTY_FLAG=""
if [ -t 0 ] && [ -t 1 ]; then
  TTY_FLAG="-it"
fi

case "$cmd" in
  access)
    docker exec $TTY_FLAG "$CONTAINER" /opt/iris-node/bin/iris-node access "$@" --config /config/config.json
    ;;
  logs)
    docker logs -f --tail 100 "$CONTAINER" "$@"
    ;;
  restart)
    docker compose -f "$INSTALL_DIR/docker-compose.yml" restart
    ;;
  stop)
    docker compose -f "$INSTALL_DIR/docker-compose.yml" down
    ;;
  start)
    docker compose -f "$INSTALL_DIR/docker-compose.yml" up -d
    ;;
  update)
    docker compose -f "$INSTALL_DIR/docker-compose.yml" pull
    docker compose -f "$INSTALL_DIR/docker-compose.yml" up -d
    ;;
  status)
    docker compose -f "$INSTALL_DIR/docker-compose.yml" ps
    ;;
  config)
    echo "$INSTALL_DIR/config.json"
    ;;
  *)
    cat <<USAGE
Iris Node CLI

Команды:
  iris-node access add <имя>      Создать именованный доступ (ссылка + QR)
  iris-node access list           Показать все активные доступы
  iris-node access revoke <имя>   Мгновенно отозвать доступ
  iris-node logs                  Показать логи сервера
  iris-node status                Статус контейнера
  iris-node restart               Перезапустить после правки конфига
  iris-node update                Обновить Docker-образ и перезапустить
  iris-node config                Показать путь к config.json
USAGE
    ;;
esac
EOF
chmod +x "$BIN_PATH"
ln -sf "$BIN_PATH" "$INSTALL_DIR/iris-node"

echo
echo "Загружаем образ $IMAGE и запускаем Iris Node..."
docker compose -f "$INSTALL_DIR/docker-compose.yml" pull
docker compose -f "$INSTALL_DIR/docker-compose.yml" up -d

echo "Ожидаем готовности контейнера..."
for _ in $(seq 1 30); do
  if docker exec iris-node test -f /data/iris-node.db 2>/dev/null; then
    break
  fi
  sleep 1
done

echo
"$BIN_PATH" access revoke owner >/dev/null 2>&1 || true
"$BIN_PATH" access revoke "$FIRST_USER" >/dev/null 2>&1 || true
"$BIN_PATH" access add "$FIRST_USER"

CLI_CMD="iris-node"
if ! command -v iris-node >/dev/null 2>&1; then
  CLI_CMD="$BIN_PATH"
fi

echo
echo "Готово! Управление доступами:"
echo "  $CLI_CMD access add <имя>"
echo "  $CLI_CMD access list"
echo "  $CLI_CMD access revoke <имя>"
echo "Конфиг: $INSTALL_DIR/config.json"
