# Iris

Лёгкий самостоятельный Android-клиент и self-hosted сервер записей (**Iris Node**) для камер iCSee (Kotlin, Jetpack Compose, Material 3 Expressive).

## Возможности

- **Два режима подключения**:
  - **Прямой вход по аккаунту iCSee** с автоопределением региона, шифрованием сессии и пароля через Android Keystore (AES-256-GCM) и автоматическим обновлением `rps`/`pms` кодов доступа.
  - **Подключение к серверу Iris Node** без входа в iCSee на телефоне — все потоки, архив и события раздаёт ваш сервер по HTTPS + WebSocket (поддерживаются как домены с обычным TLS, так и VPS по IP с SPKI certificate pinning).
- **Список камер** с реальной проверкой статуса онлайн/офлайн и превью последнего кадра.
- **Прямой эфир**: аппаратное декодирование HEVC (`MediaCodec` → `Surface` с `setOutputSurface`), неблокирующий звук G.711 A-law с поддержкой `AudioFocus`, переключение `HD`/`SD`, pinch-to-zoom, режим кадрирования для двухлинзовых камер (`Обе` / `Верх` / `Низ`), полноэкранный ландшафтный режим, снимки в `Pictures/Iris` и поворот камеры (PTZ).
- **События**: лента уведомлений с фильтрами по камере и типу события, кэшированием снимков (Coil 3) и полноэкранным просмотром с зумом и сохранением.
- **Архив**:
  - SD-карта камеры (в прямом режиме);
  - серверный архив MP4 с перемоткой (Media3 ExoPlayer по HTTP `Range`) и сохранением видео в `Movies/Iris` (в режиме Iris Node).

## Сервер записей (Iris Node)

Лёгкий Docker-сервер (`ghcr.io/makriq-fun/iris-node:latest`, `linux/amd64` + `linux/arm64`), переиспользующий модуль `:protocol`:
- **Режимы записи** (задаются в `config.json` глобально и/или по каждой камере):
  - `motion` (**Вариант А**, `keepStreamAlive: true`) — HD-поток держится в RAM pre-buffer (~12 сек), на диск пишутся только клипы при движении без потери начала события; мгновенный старт Live.
  - `motion` (**Вариант Б**, `keepStreamAlive: false`) — камера не стримит в простое (экономия трафика), подключение в HD происходит по тревоге.
  - `sd_continuous_hd_motion` — постоянная запись в SD (`Extra1`) с автоматическим переключением на HD (`Main`) при обнаружении движения/тревоги.
  - `continuous` — непрерывная запись 24/7 сегментами MP4.
  - `sd_sync` — периодическая выгрузка роликов с SD-карты камеры.
- **Именованные доступы** без перезапуска сервера (`iris-node access add/list/revoke`) с выводом ссылки `iris://node?...` и QR-кода в терминал.
- **Авто-TLS** (самоподписанный ECDSA-сертификат с SPKI-пином для VPS без домена) и автоматическая ротация хранилища по `maxGb` и `retentionDays`.

Подробная инструкция по развёртыванию: [node/README.md](node/README.md).

## Архитектура

- `:protocol` — чистый Kotlin/JVM-модуль протокола (AMS, статус 6510 с фолбэком на `MULTIQUERY`, выбор релея, 6611 TCP-сессия с потокобезопасным XOR и KeepAlive, XStream-демультиплексор, PMS-события, общие DTO и TLS-пиннинг Iris Node).
- `:node` — серверный модуль Iris Node (Ktor Netty, SQLite WAL, `GopRingBuffer`, `ffmpeg -c:v copy -c:a aac` ремуксинг в `+faststart` MP4, ротация диска, CLI управления доступами, Docker).
- `:app` — Android-приложение: потокобезопасный медиа-пайплайн (`HevcSpsParser`, `HevcDecoder`, `AudioSink`, `LivePlayer`, Media3 ExoPlayer для MP4), ViewModel + типобезопасная навигация, Material 3 Expressive.

## Сборка

```bash
./gradlew :protocol:test
./gradlew :node:test
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```
