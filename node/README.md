# Iris Node

Лёгкий self-hosted сервер записи и рестриминга для Android-приложения **Iris**.
Собирается автоматически в GitHub Actions и публикуется в GHCR (`linux/amd64` и `linux/arm64`):

```
ghcr.io/makriq-fun/iris-node:latest
```

## Быстрая установка на VPS / домашний сервер

```bash
curl -fsSL https://raw.githubusercontent.com/makriq-fun/iris/main/node/install.sh | sudo bash
```

Скрипт:
1. Установит Docker (если его нет).
2. Интерактивно спросит адрес/порт, аккаунт iCSee, режим записи (включая выбор между **Вариантом А** и **Вариантом Б** для записи по движению), лимит диска и имя первого устройства.
3. Запустит контейнер `iris-node`, установит команду `iris-node` в `/usr/local/bin/iris-node` и выведет ссылку `iris://node?...` + QR-код.
4. Скопируйте ссылку `iris://node?...` и нажмите **«Вставить ссылку iris:// из буфера»** на экране входа в приложении Iris (вкладка **«Сервер Iris»**).

> **Совет:** для ноды удобно создать отдельный аккаунт iCSee и расшарить на него нужные камеры из основного аккаунта — так сессии точно не будут конфликтовать.

## Управление доступами (без перезапуска сервера)

У каждого устройства своё имя, токены хранятся в SQLite в виде SHA-256 хэшей, отзыв срабатывает мгновенно (включая активные Live-подключения):

```bash
iris-node access add max-phone    # создать доступ и вывести ссылку iris:// + QR
iris-node access list             # список всех доступов (имя, создан, последняя активность)
iris-node access revoke wife      # мгновенно отозвать доступ
```

Прочие команды:
```bash
iris-node status                  # статус контейнера
iris-node logs                    # логи в реальном времени
iris-node config                  # путь к config.json (/opt/iris-node/config.json)
iris-node restart                 # перезапуск после правки конфига
iris-node update                  # скачать свежий образ из GHCR и перезапустить
```

## Настройка режимов записи (`config.json`)

Пример полного конфига — в [config.example.json](config.example.json).

### Режимы `recording.mode`
- **`motion`** — запись клипов в HD только при обнаружении движения/событий:
  - **Вариант А (`motion.keepStreamAlive: true`)** — HD-поток держится в RAM pre-buffer (`preBufferSeconds`, по умолчанию 12 сек). Пока тихо, на диск ничего не пишется; при движении в MP4 попадают 12 секунд *до* сработки и `postBufferSeconds` после. Live в приложении стартует мгновенно.
  - **Вариант Б (`motion.keepStreamAlive: false`)** — в простое видеопоток не тянется (минимальный трафик), нода подключается в HD при появлении события камеры (или по запросу при открытии Live в приложении).
- **`sd_continuous_hd_motion`** — постоянная запись в SD (`Extra1`) сегментами по `segmentMinutes`, а при обнаружении движения/тревоги автоматическое переключение на HD (`Main`) до завершения события + `postBufferSeconds`, затем возврат в SD.
- **`continuous`** — круглосуточная запись 24/7 сегментами по `storage.segmentMinutes` (по умолчанию 5 мин).
- **`sd_sync`** — периодическая выгрузка новых роликов с SD-карты камеры.
- **`off`** — только Live-рестрим и архив событий без записи видео.

### Переопределение настроек на конкретную камеру
```json
"recording": {
  "mode": "sd_continuous_hd_motion",
  "quality": "HD",
  "motion": { "keepStreamAlive": true, "preBufferSeconds": 12, "postBufferSeconds": 20 }
},
"cameras": {
  "only": [],
  "overrides": {
    "SERIAL_ДАЧА": { "mode": "motion", "keepStreamAlive": false },
    "SERIAL_ВХОД": { "mode": "continuous", "quality": "HD" }
  }
}
```
*(Старый плоский формат `config.json` из v1.2 также поддерживается автоматически.)*

## Локальная сборка Docker-образа

```bash
docker build -f node/Dockerfile -t iris-node:local .
```
