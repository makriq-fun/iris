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

## Локальная детекция людей (`detection`)

Iris Node содержит встроенный нативный бинарник `iris-detector` (C++ + NCNN, без Python) с моделью `yolov8n.ncnn` (по умолчанию вход `640×384`, FP16).

Три режима на каждую камеру (`detection.mode` или `cameras.overrides.<SERIAL>.detection.mode`):
- **`icsee`** (по умолчанию) — текущее поведение, детектор не запускается.
- **`compare`** — iCSee продолжает управлять записью и уведомлениями, а локальная модель параллельно пишет срабатывания и снимки с рамками в отдельную таблицу `local_detections` для сравнения без двойных уведомлений.
- **`local`** — локальная детекция сама запускает HD-запись, сохраняет события в `events` (с `source: "local"` и `confidence`) и отправляет уведомления. Тревоги iCSee `HUMAN` / `MOTION` на этой камере игнорируются.

Полезные параметры:
- `lens`: `"bottom"` (нижний объектив 2-линзовой камеры), `"top"` или `"full"`.
- `fps`, `confidence`, `confirm` (`hits` / `window` / `maxWindowSeconds`), `cooldownSeconds`.
- `excludeZones`: массив нормализованных прямоугольников `{ "x0", "y0", "x1", "y1" }` (`0..1`) для статических ложных объектов (цветок, куртка).
- `threads`, `cpuCores` (например `"0,1"` — привязка процесса через `taskset` к энергоэффективным ядрам ARM).
- `modelParam` / `modelBin`: путь к своей NCNN-модели.

API для мониторинга и сравнения (с Bearer-токеном):
- `GET /api/v1/cameras/{serial}/detections?limit=80`
- `GET /api/v1/detections/{id}/image`
- `GET /api/v1/cameras/{serial}/detection/stats` (латентность median/p95, dropped frames, 24h сравнение `matched` / `localOnly` / `icseeOnly`)

> **Лицензия модели:** `yolov8n.ncnn` распространяется под **AGPL-3.0** (см. [THIRD_PARTY_NOTICES.md](../licenses/THIRD_PARTY_NOTICES.md)). Для сборки образа без весов модели: `--build-arg DETECTOR_BUNDLE_MODEL=false`.

## Локальная сборка Docker-образа

```bash
docker build -f node/Dockerfile -t iris-node:local .
```
