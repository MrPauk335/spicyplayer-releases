# SpicyPlayer (Android)

Open-source Android-плеер на чистой Java (без Gradle и AndroidX): оффлайн-режим, прямой стриминг полных треков, синхронизированные тексты песен, друзья и совместное прослушивание с очередью, Blend-миксы, модульные темы и JS-плагины.

## Скачать APK
- Последний релиз: [GitHub Releases](https://github.com/MrPauk335/spicyplayer-releases/releases/latest)
- Прямая ссылка: [SpicyPlayer.apk](https://github.com/MrPauk335/spicyplayer-releases/releases/latest/download/SpicyPlayer.apk)

После установки приложение само проверяет обновления через `update.json` в GitHub Releases, скачивает APK с проверкой `SHA-256` и запускает системный установщик Android.

## Основные возможности
- **Оффлайн-режим:** мгновенный запуск без интернета, плоский баннер со списком локальных треков, кэш текстов песен (`files/lyrics`) и профилей исполнителей (`files/artists`).
- **Прямой стриминг полных треков:** локальный HTTP Range-прокси (`StreamProxy`, `127.0.0.1`) без обязательного скачивания всей медиатеки.
- **Умный кэш и экспорт в AIMP:** автоскачка выключена по умолчанию, настраиваемый лимит (`256 / 512 / 1024 МБ`), очистка редко слушаемых в 1 тап, экспорт в `Music/SpicyPlayer` через `MediaStore`.
- **Тексты песен:** поддержка `Spicy Lyrics` API (послоговая синхронизация), `Spotify color-lyrics` и `LRCLIB`, дисковый кэш, автоскролл, фоновый снег.
- **Плейлисты и импорт/экспорт:** свои плейлисты, импорт из текста / `M3U8` / `JSON`, экспорт в текст, `M3U8` и `JSON`.
- **Друзья и совместное прослушивание:** без своего сервера (MQTT поверх TLS `broker.hivemq.com:8883`), профили, настройки приватности, ссылки-приглашения `spicyplayer://join/<CODE>`, системные уведомления, передача очереди треков и Blend-миксы.
- **Магазин тем и JS-плагинов (Spicetify-style):** темы меняют не только цвета, но и раскладку (`classic`, `fullbleed`, `vinyl`, `minimal`), стиль навигации (`bottom`, `pill`, `icons_only`), мини-плеер (`floating`, `docked`, `compact`) и модули Главной; встроенный JS-рантайм `window.SpicyAPI`.
- **Автономность:** ПК и аккаунт Spotify не обязательны (есть поиск и рекомендации через Deezer API). Опционально поддерживается импорт из Spotify и Spotify Connect.

## Требования
- Android 7.0+ (API 24+, `targetSdkVersion 35`).

## Сборка из исходников (без Gradle)
Нужны:
- JDK 11+ (или JBR из Android Studio)
- Android SDK `platforms/android-35` и `build-tools/35.0.0`
- Git Bash и Python 3

Запуск:
```bash
bash build.sh
```
При первой сборке автоматически сгенерируется локальный keystore `keys/spicyplayer.p12` (он в `.gitignore` — храните его в безопасности и не публикуйте). Пароль можно переопределить через переменную окружения `SPICY_KS_PASS`.

Готовый APK появится в `dist/SpicyPlayer.apk`.

### Версионирование и публикация OTA-обновления
- Версия задаётся в `version.properties` (`VERSION_CODE`, `VERSION_NAME`).
- Публикация в свой репозиторий GitHub Releases: `publish_update.ps1` / `publish_update.bat` (нужен `gh` CLI).

## Структура проекта
- `src/dev/mrpauk/spicyplayer/` — исходный код приложения
- `res/` — векторные иконки, цвета и `network_security_config.xml`
- `assets/fonts/` — шрифты интерфейса и текстов
- `docs/design_interface.md` — спецификация дизайна интерфейса
- `pc/spicy-pc-sync.js` — опциональный компаньон для Spicetify

## Лицензия
Проект распространяется под лицензией [MIT](LICENSE).
