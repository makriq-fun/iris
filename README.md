<div align="center">

<img src="docs/assets/iris-logo.svg" alt="Iris" width="96" height="96" />

# Iris

**Лёгкий Android-клиент и self-hosted NVR-сервер (Iris Node) для камер iCSee**

*Kotlin · Jetpack Compose · Material 3 Expressive · Ktor · Docker*

[![Release](https://img.shields.io/github/v/release/makriq-fun/iris?style=flat-square&color=006B60&label=Release)](https://github.com/makriq-fun/iris/releases/latest)
[![CI](https://img.shields.io/github/actions/workflow/status/makriq-fun/iris/ci.yml?branch=main&style=flat-square&label=CI)](https://github.com/makriq-fun/iris/actions/workflows/ci.yml)
[![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/makriq-fun/iris/releases/latest)
[![Docker](https://img.shields.io/badge/GHCR-iris--node-2496ED?style=flat-square&logo=docker&logoColor=white)](https://github.com/makriq-fun/iris/pkgs/container/iris-node)

[Скриншоты](#-скриншоты) · [Возможности](#-возможности) · [Iris Node](#-сервер-записей-iris-node) · [Архитектура](#-архитектура) · [Установка и сборка](#-установка-и-сборка)

</div>

---

## 📸 Скриншоты

Экраны Compose на демонстрационных данных. В плеере показан статичный кадр.

<div align="center">
<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/redesign/list.png" alt="Камеры" width="240" /><br />
      <sub><b>Камеры</b></sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/redesign/live.png" alt="Прямой эфир" width="240" /><br />
      <sub><b>Прямой эфир</b></sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/redesign/events.png" alt="События" width="240" /><br />
      <sub><b>События</b></sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/redesign/list-light.png" alt="Светлая тема" width="240" /><br />
      <sub><b>Светлая тема</b></sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/redesign/live-light.png" alt="Эфир и события" width="240" /><br />
      <sub><b>Эфир и события</b></sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/redesign/events-light.png" alt="Фильтры событий" width="240" /><br />
      <sub><b>Фильтры событий</b></sub>
    </td>
  </tr>
  <tr>
    <td align="center" width="33%">
      <img src="docs/screenshots/redesign/grid.png" alt="Сетка камер" width="240" /><br />
      <sub><b>Сетка камер</b></sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/redesign/archive.png" alt="Архив по часам" width="240" /><br />
      <sub><b>Архив по часам</b></sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/screenshots/redesign/login.png" alt="Подключение" width="240" /><br />
      <sub><b>Подключение</b></sub>
    </td>
  </tr>
</table>
</div>

---

## ✨ Возможности

### Два режима подключения
- **Сервер Iris Node** — работа без входа в iCSee на телефоне: все потоки, архив и события раздаёт ваш сервер по HTTPS + WebSocket. Подключение в один тап по QR-коду или ссылке `iris://node?...` (поддерживаются как домены с обычным TLS, так и VPS по IP с SPKI certificate pinning).
- **Прямой вход по аккаунту iCSee** — автоопределение региона, шифрование сессии и пароля в Android Keystore (AES-256-GCM) и автоматическое обновление `rps`/`pms` кодов доступа.

### Прямой эфир и управление
- Аппаратное декодирование **HEVC** (`MediaCodec` → `Surface` с `setOutputSurface`) и неблокирующий звук **G.711 A-law** с поддержкой `AudioFocus`.
- Переключение качества **HD / SD** на лету, **pinch-to-zoom**, полноэкранный ландшафтный режим и снимки в `Pictures/Iris`.
- Режим кадрирования для **двухлинзовых камер** (`Обе` / `Верх` / `Низ`) и управление поворотом **PTZ**.

### События и архив
- **Общая лента событий** с фильтрами по дате, камере и типу (люди, движение, авто, животные и др.), кэшированием снимков (Coil 3), полноэкранным просмотром и нативными уведомлениями.
- **Архив**: просмотр записей с SD-карты камеры (в прямом режиме) или серверного архива MP4 с перемоткой (Media3 ExoPlayer по HTTP `Range`), закреплением важных клипов и сохранением в `Movies/Iris`.

### Интерфейс
- **Material 3 Expressive** (шрифт Onest, тёмная и светлая темы, опциональные динамические цвета Android 12+).
- Обзор с крупной первой камерой, сетка и список, плавающая панель навигации со свайпами, настройка порядка камер долгим нажатием в списке и встроенная проверка обновлений из GitHub Releases.

---

## 🖥️ Сервер записей (Iris Node)

Лёгкий self-hosted Docker-сервер (`ghcr.io/makriq-fun/iris-node:latest`, `linux/amd64` + `linux/arm64`), переиспользующий общий модуль `:protocol`.

### Быстрая установка на VPS или домашний сервер

```bash
curl -fsSL https://raw.githubusercontent.com/makriq-fun/iris/main/node/install.sh | sudo bash
```

Скрипт установит Docker (если нужен), проведёт интерактивную настройку, запустит контейнер и выведет ссылку `iris://node?...` + QR-код для подключения телефона.

### Режимы записи (`config.json`)

Режим задаётся глобально и/или индивидуально для каждой камеры:

| Режим | Как работает | Когда удобен |
| --- | --- | --- |
| `motion` *(Вариант А, `keepStreamAlive: true`)* | HD-поток держится в RAM pre-buffer (~12 сек), на диск пишутся только клипы при движении без потери начала события; мгновенный старт Live | Лучший баланс: экономия диска + полный контекст события |
| `motion` *(Вариант Б, `keepStreamAlive: false`)* | Камера не стримит в простое, подключение в HD происходит по тревоге или при открытии Live | Минимальный сетевой трафик (мобильный интернет / дача) |
| `sd_continuous_hd_motion` | Постоянная запись в SD (`Extra1`) с автопереключением на HD (`Main`) при движении или тревоге | Непрерывная история + чёткие детали в момент события |
| `continuous` | Непрерывная запись 24/7 сегментами MP4 | Максимальная полнота архива |
| `sd_sync` | Периодическая выгрузка роликов с SD-карты камеры | Резервное копирование SD-карты |
| `off` | Только Live-рестрим и события без записи видео | Лёгкий прокси-режим |

- **Именованные доступы** без перезапуска сервера (`iris-node access add / list / revoke`) с мгновенным отзывом токенов.
- **Авто-TLS** (самоподписанный ECDSA-сертификат с SPKI-пином для VPS без домена) и авто-ротация диска по `maxGb` и `retentionDays`.

> Подробная документация по развёртыванию и конфигурированию: **[node/README.md](node/README.md)**

---

## 🧩 Архитектура

```mermaid
flowchart LR
    App["Android-приложение (:app)\nJetpack Compose · MediaCodec · ExoPlayer"]
    Node["Iris Node (:node)\nKtor · SQLite WAL · FFmpeg · Docker"]
    Proto["Общий протокол (:protocol)\nAMS · 6510/6611 · XStream · PMS · TLS Pinning"]
    Cam["Камеры и облако iCSee"]

    App -->|HTTPS + WebSocket| Node
    App -.->|Прямой режим| Cam
    Node -->|Рестрим и запись| Cam
    App --- Proto
    Node --- Proto
```

| Модуль | Назначение |
| --- | --- |
| [`:protocol`](protocol) | Чистый Kotlin/JVM-модуль протокола: AMS, статус 6510 с фолбэком на `MULTIQUERY`, выбор релея, 6611 TCP-сессия с потокобезопасным XOR и KeepAlive, XStream-демультиплексор, PMS-события, общие DTO и TLS-пиннинг Iris Node. |
| [`:node`](node) | Self-hosted сервер Iris Node: Ktor Netty, SQLite WAL, `GopRingBuffer`, ремуксинг `ffmpeg -c:v copy -c:a aac` в `+faststart` MP4, ротация диска, CLI управления доступами и мультиархитектурный Docker-образ. |
| [`:app`](app) | Android-клиент: потокобезопасный медиа-пайплайн (`HevcSpsParser`, `HevcDecoder`, `AudioSink`, `LivePlayer`, Media3 ExoPlayer), ViewModel + типобезопасная навигация, Material 3 Expressive. |

---

## 🚀 Установка и сборка

### Готовый APK
Скачайте последнюю версию на странице **[Releases](https://github.com/makriq-fun/iris/releases/latest)**.

### Сборка из исходников

```bash
# Тесты всех модулей
./gradlew :protocol:test
./gradlew :node:test
./gradlew :app:testDebugUnitTest

# Сборка debug APK
./gradlew :app:assembleDebug
```

---

<div align="center">
<sub>Шрифт Onest распространяется по лицензии <a href="licenses/OFL-Onest.txt">SIL Open Font License 1.1</a>.</sub>
</div>
