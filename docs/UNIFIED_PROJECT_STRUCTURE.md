# Единая структура исходного проекта H-Orchestra

## 1. Зафиксированные архитектурные решения

- Целевой репозиторий: `AlexGU17/my-android-app`.
- Рабочая ветка интеграции: `integration/h-orchestra-unified-2026-12-10`.
- Базовая ветка: `build/h-orchestra-apk-2026-12-10`.
- Ветка `main` не изменяется.
- Android `applicationId = app.horchestra` — неизменяемое требование.
- `namespace = com.horchestra` сохраняется, поскольку ему соответствуют текущие Kotlin-пакеты и относительные имена компонентов Manifest.
- `applicationId = app.horchestra` задаёт идентификатор устанавливаемого приложения; namespace и applicationId намеренно различаются.
- Целевая платформа: Android 15+, compileSdk/targetSdk 35 на начальном этапе.
- Kotlin/JVM target 17.
- Существующий Jetpack Compose UI целевого приложения сохраняется.
- Единственный Orchestrator в итоговой системе; второй параллельный центр оркестрации не создаётся.
- Локальная генеративная LLM и локальные эмбеддинги — разные подсистемы.
- HODS подключается отдельным этапом и не блокирует основное приложение.
- Active Inference не разрабатывается и не включается в архитектуру.

## 2. Источники и их роль

### Целевой Android-проект

Исходный проект `my-android-app-main` из загруженного архива содержит Compose UI, чат, историю, настройки, OpenAI-compatible и GigaChat провайдеры, QueryRouter, Orchestrator, агрегацию ответов, PromptGuard и Redactor. Он задаёт основу пользовательского приложения.

В репозитории есть более поздняя рабочая ветка `build/h-orchestra-apk-2026-12-10`. При интеграции базой служит именно актуальная ветка репозитория, а не более ранний ZIP-снимок.

### Архитектурный каркас

Архив `h-orchestra-skeleton` содержит Room, DAO, Hilt, Orchestrator, ParallelExecutor, маршрутизаторы, анализ ответов, адаптеры OpenAI/DeepSeek/Qwen/GigaChat/YandexGPT, Keystore, экспорт, журналирование и HODS. Код каркаса имеет Android namespace/applicationId `com.horchestra`; его Android-конфигурацию нельзя копировать поверх целевого приложения без адаптации.

## 3. Целевая структура каталогов

На первом этапе сохраняется один Gradle-модуль `:app`. Пакеты вводятся постепенно, без массового переименования файлов до успешной промежуточной сборки.

```text
app/src/main/java/app/horchestra/
  HOrchestraApp.kt
  presentation/
    navigation/
    chat/
    history/
    providers/
    models/
    settings/
    components/
  application/
    Orchestrator.kt
    ParallelExecutor.kt
    AnalysisPipeline.kt
    StreamingCoordinator.kt
    usecase/
  domain/
    model/
    provider/
    routing/
    result/
    error/
  providers/
    api/
    common/
    openai/
    openai_compatible/
    deepseek/
    qwen/
    gigachat/
    yandexgpt/
    local/
  routing/
    lexical/
    complexity/
    semantic/
    hybrid/
  analysis/
    normalization/
    claims/
    consensus/
    conflicts/
    numeric/
    judge/
  embedding/
    api/
    local/
    remote/
    model/
    processing/
  localruntime/
    api/
    model/
    inference/
    storage/
  data/
    database/
    entity/
    dao/
    repository/
    migration/
  security/
    keystore/
    secrets/
    promptguard/
    redaction/
  networking/
    http/
    streaming/
  logging/
  reporting/
  export/
  di/
  hods/
    git/
    projects/
    tasks/
    agents/
    builds/

app/src/test/java/app/horchestra/
app/src/androidTest/java/app/horchestra/
docs/
  UNIFIED_PROJECT_STRUCTURE.md
  MODULE_MIGRATION_SPEC.md
  BUILD_AND_ACCEPTANCE_PLAN.md
```

## 4. Правила владения компонентами

- UI и пользовательские сценарии принадлежат целевому приложению.
- Orchestrator, ParallelExecutor, маршрутизация и аналитический конвейер после интеграции имеют по одной реализации.
- ProviderManager/Registry — единая точка регистрации; Room является постоянным источником метаданных провайдеров и моделей.
- SecretStore имеет одну реализацию зашифрованного хранения, использующую Android Keystore.
- Room хранит историю, метаданные провайдеров, результаты анализа и журналы в рамках определённой политики хранения.
- DataStore/Preferences используются только для пользовательских настроек, которые не требуют реляционных связей.
- HTTP-клиент, retry, timeout, circuit breaker и streaming transport не дублируются в отдельных адаптерах без необходимости.
- Провайдеры реализуют общий контракт обычного и потокового ответа; провайдер, не поддерживающий streaming, явно сообщает об этом.
- Локальная генерация реализуется через отдельный LocalLLMProvider; EmbeddingRuntime не переиспользуется как генеративный runtime.
- HODS остаётся изолированной функциональной областью.

## 5. Конфигурация Android

В целевом `app/build.gradle.kts` сохраняются:
- `namespace = "com.horchestra"`
- `applicationId = "app.horchestra"`
- `minSdk = 35`
- `targetSdk = 35`
- Java/Kotlin target 17

Версии Gradle, Kotlin, Compose, Room, Hilt, KSP и библиотек должны быть согласованы в одном dependency graph. Не копировать build.gradle.kts каркаса целиком поверх целевого файла. Добавлять только проверенные недостающие зависимости и плагины.

## 6. Ограничения

Структура является целевым планом, а не утверждением, что все каталоги и функции уже реализованы. Каждый перенос выполняется отдельными небольшими коммитами с проверкой компиляции и тестов. До завершения миграции старые реализации удаляются только после подтверждения отсутствия ссылок и эквивалентного покрытия тестами.
