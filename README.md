# VibeDroid

AI coding agent для Android без root: OpenCode (`opencode serve`) + умный fallback-роутер
OpenAI-совместимых провайдеров, работающие внутри встроенной среды (нативный Bun для Android
и Alpine Linux в PRoot).

## Что внутри

- **Agent** — чат с OpenCode: потоковые ответы, Markdown с подсветкой кода, блоки размышлений,
  карточки вызовов инструментов с подтверждением доступа, diff-просмотр, плавающая капсула
  «проект / модель / навыки / ветка».
- **Git & Releases** — вход через OAuth 2.0 Device Flow (GitHub и GitLab), клонирование,
  статус, коммит, push, публикация релизов с AI-генерацией заметок и вложениями.
- **Store & Extensions** — каталог плагинов, навыков и MCP-серверов (встроенный `index.json`
  или свой URL), установка в один тап, включение/выключение, редактор `SKILL.md` и
  генератор `plugin.json` + `index.js`.
- **Engine & Providers** — переключение языка интерфейса (7 локалей), встроенные бесплатные
  модели OpenCode (OpenCode Zen, без API-ключа), пул API-ключей с проверкой и приоритетами
  (OpenRouter, Gemini, NVIDIA NIM, Groq, Cerebras, Mistral, Ollama, custom), Alpine-терминал,
  редакторы `opencode.json`, `router.json` и `AGENTS.md`, статус процессов и управление движком.

## Стек

Kotlin, Jetpack Compose, Material 3 Expressive-стилистика (динамические цвета, формы 24/28 dp,
анимации переходов), MVVM/MVI, Hilt, Coroutines/Flow, Ktor Client (SSE + REST), OkHttp,
kotlinx.serialization, Apache Commons Compress, DataStore, EncryptedSharedPreferences.

Минимальная версия: Android 9 (API 28), только `arm64-v8a`.

## Сборка

1. Скачайте бинарники и бандл OpenCode (нужны `curl`, `unzip`, `tar`, `ar`/`dpkg-deb`,
   а для OpenCode — установленный Bun):

   ```bash
   scripts/fetch-binaries.sh
   ```

   Скрипт кладёт `libbun.so`, `libproot.so`, `libproot-loader.so`, `libtalloc.so`,
   `libandroid-shmem.so` в `app/src/main/jniLibs/arm64-v8a/` и собирает OpenCode в
   `app/src/main/assets/opencode/`.

2. Соберите APK:

   ```bash
   ./gradlew assembleDebug
   ```

   При необходимости можно заранее задать OAuth Client ID через `gradle.properties`
   (`vibedroid.githubClientId`, `vibedroid.gitlabClientId`) или указать их в приложении
   в разделе Git.

## Локализация

- 7 языков: English (`values`), Русский (`values-ru`), Українська (`values-uk`),
  简体中文 (`values-zh-rCN`), Español (`values-es`), Português (Brasil) (`values-pt-rBR`),
  Deutsch (`values-de`). Все файлы содержат одинаковый набор ключей.
- Ни одна UI-строка не захардкожена в Composables — используется `stringResource(R.string.*)`.
- Переключение языка в приложении — через per-app locales (`AppCompatDelegate.setApplicationLocales`).
- Скрипт `scripts/translate_strings.py` переводит недостающие ключи и проверяет паритет:

  ```bash
  python3 scripts/translate_strings.py              # дополнить пропущенные ключи
  python3 scripts/translate_strings.py --check      # проверить ключи и плейсхолдеры
  python3 scripts/translate_strings.py --langs es   # только выбранные локали
  ```

## Структура

```
app/src/main/java/dev/vibedroid/app/
  config/      OpenCodeConfigManager (opencode.json, router.json, AGENTS.md, skills, plugins)
  data/
    auth/      DeviceAuthManager (OAuth Device Flow, EncryptedSharedPreferences)
    model/     доменные модели и каталог провайдеров
    network/   OpenCodeClient (Ktor: SSE событий, сессии, permissions, router)
    prefs/     AppPreferences (DataStore)
    repo/      GitReleaseRepository, VibeStoreRepository
  engine/      LinuxSandboxManager (PRoot + Alpine), BunEngineManager, сервис движка
  ui/          Compose-экраны и компоненты (Agent, Git, Store, Engine, Onboarding)
  util/        LanguageManager, DiffUtil, ArchiveExtractor
app/src/main/assets/
  router/proxy.ts     локальный fallback-роутер на Bun (порт 4097)
  store/index.json    встроенный каталог расширений
  opencode/           бандл OpenCode (заполняется скриптом)
scripts/
  fetch-binaries.sh   загрузка нативных библиотек и OpenCode
  translate_strings.py локализация и проверка паритета строк
```
