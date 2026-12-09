# Iris

Лёгкий самостоятельный Android-клиент для камер iCSee (Kotlin, Jetpack Compose, Material 3 Expressive).

## Возможности

- **Вход по аккаунту iCSee** с автоопределением региона, шифрованием сессии и пароля через Android Keystore (AES-256-GCM) и автоматическим обновлением `rps`/`pms` кодов доступа.
- **Список камер** с реальной проверкой статуса онлайн/офлайн и превью последнего кадра.
- **Прямой эфир**: аппаратное декодирование HEVC (`MediaCodec` → `Surface` с `setOutputSurface`), неблокирующий звук G.711 A-law с поддержкой `AudioFocus`, переключение `HD`/`SD`, pinch-to-zoom, режим кадрирования для двухлинзовых камер (`Обе` / `Верх` / `Низ`), полноэкранный ландшафтный режим, снимки в `Pictures/Iris` и поворот камеры (PTZ).
- **События**: лента уведомлений с фильтрами по камере и типу события, кэшированием снимков (Coil 3) и полноэкранным просмотром с зумом и сохранением.
- **Архив SD-карты**: выбор даты и воспроизведение записей с возвратом в прямой эфир.

## Архитектура

- `:protocol` — чистый Kotlin/JVM-модуль протокола (AMS, статус 6510 с фолбэком на `MULTIQUERY`, выбор релея, 6611 TCP-сессия с потокобезопасным XOR и KeepAlive, XStream-демультиплексор, PMS-события).
- `:app` — Android-приложение: потокобезопасный медиа-пайплайн (`HevcSpsParser`, `HevcDecoder`, `AudioSink`, `LivePlayer`), ViewModel + типобезопасная навигация, Material 3 Expressive (`MaterialExpressiveTheme`, `MotionScheme.expressive()`, вариативный шрифт Onest).

## Сборка

```bash
./gradlew :protocol:test
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```
