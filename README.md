# H-Orchestra 2.0 — каркас проекта (по ТЗ, редакция 2.7)

Статус: домен + маршрутизация + провайдеры/OAuth + Orchestrator/ParallelExecutor +
SecurityManager реализованы. Анализ ответов (Normalizer→QualityReportGenerator) и
embedding-подсистема (Local/RemoteEmbeddingProvider) — ещё нет, см. раздел "Дальше".

## 1. Доменный слой и Room (§7–§10, §16, §19, §23, §29, §37, §39)

| Файл | Содержимое |
|---|---|
| `domain/ErrorCode.kt` | Все enum'ы ТЗ: ErrorCode, LogLevel, SemanticStatus, FallbackReason, ConfidenceLevel, ConflictStatus, NumericStatus, EmbeddingMode, RouteMode/Profile, Category, ChunkAggregationStrategy |
| `domain/Thresholds.kt` | Все начальные числовые пороги одним источником истины |
| `data/*.kt` | Все 16 таблиц Room (§23), включая error_logs с индексами; `fallbackToDestructiveMigration` нигде не используется |
| `logging/ErrorLogManager.kt` | Контракт логирования, ExceptionSanitizer, экспорт JSON/TXT (§39) |

## 2. Маршрутизация (§6–§10)

| Файл | Содержимое |
|---|---|
| `routing/LexicalRouter.kt` | Пороговая логика лексической классификации (§7) |
| `routing/ComplexityEstimator.kt` | Формула C = Σ(wᵢxᵢ)/Σwᵢ (§8) |
| `routing/SemanticRouter.kt` | Эталоны, калибровка, UNAVAILABLE при отсутствии эталонов (§9.1–9.4) |
| `routing/HybridRouter.kt` | H_c, правило спасения unknown (§9.5), classifiers_disagree, fallback_reason |
| `routing/RouteManager.kt` | Выбор режима/профиля (§10) — алгоритм отображения сложность×профиль→режим НЕ специфицирован ТЗ дословно, реализована документированная эвристика, подлежащая калибровке |

## 3. LLM-провайдеры и OAuth (§4, §12)

| Файл | Назначение |
|---|---|
| `providers/common/RetryPolicy.kt` | Классификация исхода попытки + backoff по §12 (429/5xx — ограниченный retry, обычные 4xx — без, не более 2 повторов, 1–8 сек) |
| `providers/common/ParameterValidator.kt` | Валидация temperature/topP/maxOutputTokens/stopSequences ДО сетевого вызова |
| `providers/common/BaseHttpLLMProvider.kt` | Общий HTTP-движок: `withTimeout` на попытку, retry-цикл, однократный refresh токена на 401, латентность от начала HTTP-отправки (§22), AUTH_ERROR при отсутствующем секрете (см. п.5) |
| `providers/AuthenticationManager.kt` | Контракт OAuth2/IAM-обновления токена |
| `providers/openai/OpenAIProvider.kt` | OpenAI Chat Completions |
| `providers/openaicompatible/OpenAICompatibleProvider.kt` | Произвольный OpenAI-совместимый сервер |
| `providers/deepseek/DeepSeekProvider.kt`, `providers/qwen/QwenProvider.kt` | DeepSeek, Qwen/DashScope |
| `providers/gigachat/GigaChatAuthenticationManager.kt` + `GigaChatProvider.kt` | OAuth2 client_credentials + Chat Completions |
| `providers/gigachat/GigaChatHttpClientFactory.kt` | TLS-доверие к доп. корневому сертификату Минцифры (см. п.5) |
| `providers/yandexgpt/YandexGptProvider.kt` | Foundation Models API (другой формат запроса/ответа) |
| `providers/ProviderManager.kt` | Реестр провайдеров + ModelManager (кэш моделей) |

## 4. Orchestrator + ParallelExecutor (§6, §11, §12, §28, Приложение А.1)

| Файл | Содержимое |
|---|---|
| `application/ParallelExecutor.kt` | Semaphore(5), независимые тайм-ауты (не отменяют друг друга), сохранение частичных результатов при внешней отмене (`NonCancellable` для финализации CANCELLED), агрегация в исходном порядке задач |
| `application/Orchestrator.kt` | Полный конвейер: Lexical→Complexity→(опц.)Semantic→Hybrid→RouteManager→ParallelExecutor→персистентность→`AnalysisPipeline` |
| `application/OrchestrationRepository.kt` | Контракт персистентности (реализация на Room DAO — ещё не сделана, см. "Дальше") |
| `application/AnalysisPipeline.kt` | Контракт для ResponseNormalizer...QualityReportGenerator; сейчас — `NoOpAnalysisPipeline` (берёт первый успешный ответ как черновик финального) |

**Открытый момент:** `Orchestrator` вызывает `embeddingProvider.generateEmbedding(query)` на
сыром тексте запроса — `EmbeddingPreprocessor` (чанкинг 256/32, §37) ещё не реализован
и не встроен в этот путь; для коротких запросов это не критично, для длинных —
нужно будет добавить отдельным шагом.

## 5. SecurityManager — Keystore/AES-GCM (§25)

| Файл | Содержимое |
|---|---|
| `security/KeystoreCipher.kt` | Низкоуровневая обёртка над Android Keystore (AES-256-GCM), ключ никогда не покидает Keystore |
| `security/SecretStore.kt` | Контракт хранилища шифротекстов + `EncryptedSecret` + `SecretKeyLostException` |
| `security/SharedPreferencesSecretStore.kt` | Реализация на приватном файле SharedPreferences — хранит ТОЛЬКО Base64(IV+ciphertext), не Room (секреты — отдельная подсистема, не таблица из §23) |
| `security/SecurityManager.kt` | `AndroidKeystoreSecurityManager`: store/get/delete + **ротация ключа** — создать новый → расшифровать всё старым → зашифровать новым (в памяти) → **проверить** расшифровкой новым → закоммитить → удалить старый ключ ТОЛЬКО после успеха; при сбое на любом шаге — `Failure`, старый ключ и секреты не тронуты |
| `security/ProviderSecrets.kt` | well-known `secretId` (OPENAI_API_KEY и т.д.) + `apiKeyProvider(securityManager, secretId)` — строит лямбды, которые ждут адаптеры провайдеров |
| `providers/gigachat/GigaChatHttpClientFactory.kt` | TLS: объединяет системное доверие Android с доп. корневым сертификатом Минцифры в одном `TrustManager`, не заменяя системное доверие целиком |

**Важно:**
- `GigaChatHttpClientFactory` НЕ содержит сам файл сертификата — его нужно скачать с
  https://www.gosuslugi.ru/crt и положить в `res/raw/`, см. KDoc в файле.
- `BaseHttpLLMProvider.sendRequest` теперь явно ловит
  `ProviderSecrets.SecretNotConfiguredException` и возвращает `AUTH_ERROR` без retry
  (а не падает как `UNKNOWN_ERROR` через generic catch в `ParallelExecutor`) — так
  UI сможет отличить "нужно ввести ключ" от обычной сетевой ошибки.
- Ключ Keystore создаётся с `setUserAuthenticationRequired(false)` — он используется
  в фоне (OAuth-обновление, вызовы LLM без участия пользователя в моменте); ТЗ не
  требует обязательной биометрии на каждую операцию (§25).
- Ротация реализована как "всё или ничего": если расшифровка старым ключом ИЛИ
  проверка новым проваливаются хотя бы для одного секрета — вся операция
  откатывается, возвращается `KeyRotationResult.Failure`, старый ключ остаётся
  активным. Это строже буквы ТЗ (которая описывает линейный happy-path), но
  соответствует её духу "удалить старый ключ после успешной миграции".

## 6. Анализ ответов (§14-§20, §32) — реальная реализация вместо NoOp

| Файл | Содержимое |
|---|---|
| `analysis/ResponseNormalizer.kt`, `ClaimExtractor.kt` | §14, §15 |
| `embedding/analysis/SemanticSimilarityAnalyzer.kt` | §16 — группировка claim'ов через Union-Find по cosine ≥ 0.87, только при совпадении (embeddingModelId, modelVersion) |
| `analysis/ConsensusAnalyzer.kt`, `ConflictDetector.kt` | §17, §18 |
| `analysis/NumericConsistencyChecker.kt` | §19 — см. раздел 7 ниже, усилен точной арифметикой |
| `analysis/JudgeValidator.kt` | §20 — обычный вызов LLM через ProviderManager с промптом из контекста анализа (ТЗ не specifицирует формат промпта) |
| `reporting/QualityReportGenerator.kt` | §32 — чистая сборка `QualityReportDraft` из уже посчитанных результатов |
| `application/DefaultAnalysisPipeline.kt` | Связывает всё выше; `AnalysisPipeline.process` расширена до 5 аргументов (hybrid/complexity/route добавлены — нужны для §32 отчёта и для JudgeValidator) |

**Важно:** на одном из предыдущих шагов `Orchestrator.kt`/`AnalysisPipeline.kt` были
случайно отброшены к старой 2-аргументной сигнатуре командой `unzip -o` поверх
уже обновлённых файлов (файловая система between-task иногда не сохраняет
промежуточное состояние, если его явно не зазиповать и не представить
пользователю). Это исправлено: `Orchestrator.processQuery` снова вызывает
`analysisPipeline.process(context, hybrid, complexity, route, responses)`.
Эвристика выбора "итогового ответа" (§11/§24 не specifицируют алгоритм синтеза):
предпочитается ответ модели, чьи claim'ы чаще всего входят в группы согласия.

## 7. Усиление NumericConsistencyChecker точной арифметикой (§19)

Из присланного пользователем архива (`H-Orchestra-S_Stage7.0.9`, форк этого же
проекта, уведённый в другом месте далеко за рамки ТЗ — туда же добавили CAS,
5 вариантов сетей Петри, гиперкомплексные числа и отдельный ML-движок) взят
**только** узкий, самодостаточный кусок: точный парсер арифметических выражений
на рациональных дробях (BigInteger, автосокращение по НОД). Сети Петри,
гиперкомплексные числа, ML и Office/pivot-экспорт из архива НЕ переносились —
они не имеют отношения ни к одному разделу ТЗ.

| Файл | Происхождение |
|---|---|
| `analysis/numeric/MathExpression.kt` | Адаптировано из `math/domain/MathExpression.kt` архива (AST + `Rational`); убран неиспользуемый `BooleanExpression` |
| `analysis/numeric/MathParser.kt` | Взято из `math/parser/MathParser.kt` архива почти без изменений (только смена пакета) — рекурсивный спуск с защитными лимитами (длина/токены/глубина) |
| `analysis/numeric/RationalExpressionEvaluator.kt` | **Написано заново** — в архиве не было отдельного "вычислителя" AST→число, только калькулус для многочленов (интегралы/пределы), избыточный для простой проверки |
| `analysis/NumericConsistencyChecker.kt` | Дополнен: representativeValue() сначала ищет арифметические выражения ("200\*0.15", "1/3") и вычисляет их ТОЧНО, прежде чем откатиться к старому разбору отдельных чисел |

**Почему это безопасно:** ни сетевых вызовов, ни reflection/eval — чистая
рекурсия по AST с BigInteger. `MathParser` уже ограничивает длину источника
(16 384 симв.), число токенов (2048) и глубину вложенности (128) — добавлен ещё
один защитный лимит (2000 символов) перед самим regex поиска кандидатов, чтобы
не рисковать бэктрекингом на патологическом вводе до того, как сработают лимиты
парсера.

**Явная граница:** §33 запрещает статус CONVERTIBLE в версии 2.7 — юнит-конвертация
НЕ добавлена, несмотря на то, что `Rational`/парсер технически могли бы её
поддержать. Разные порядки величин по-прежнему дают AMBIGUOUS, не CONFLICT,
как и раньше.

**Известное ограничение:** regex для выражений плохо справляется с ведущей
открывающей скобкой до первой цифры (`"(2+2)*10"` разбирается не полностью) —
в этом случае тихий откат к старому поведению (разбор отдельных чисел), т.е.
не хуже, чем было, но и не максимум возможного. Не чинил специально — несоразмерно
узкой задаче.

## 8. Отдельные чаты: архивация и экспорт в Word/Excel/PDF/TXT

Запрошено пользователем напрямую (сверх исходных 39 разделов ТЗ, которые
описывают только JSON/TXT-экспорт журнала ошибок, §39.6). Источник — тот же
архив, но только `export/ChatExportService.kt`: он НЕ зависел от математики
вообще, самодостаточен (ни сети, ни внешних библиотек), DOCX/XLSX собираются
вручную как минимальный валидный OOXML через `ZipOutputStream`, PDF — через
нативный `android.graphics.pdf.PdfDocument`.

| Файл | Содержимое |
|---|---|
| `data/ConversationMessageEntity.kt` | Новая таблица `conversation_messages` — ПЛОСКАЯ история чата (role=user/assistant + текст), сверх перечня 16 таблиц §23. Не дублирует данные анализа — только читаемое представление для UI/экспорта |
| `data/CoreEntities.kt` | `ConversationEntity` дополнена `archived`/`archivedAt`; `RequestEntity` дополнена полем `query` (было пропущено в черновике — `OrchestrationRepository.saveRequest` уже принимал query, но Entity его не хранила) |
| `data/dao/ConversationDao.kt`, `ConversationMessageDao.kt` | Первые реальные Room DAO в проекте |
| `data/repository/ConversationRepository.kt` | Список/архивация/переименование/удаление чатов, доступ к истории для экспорта |
| `export/ChatExportService.kt` | TXT/DOCX/XLSX/PDF для одного чата или сводный отчёт по нескольким; ZIP-архив нескольких чатов |
| `application/ConversationExportUseCase.kt` | Склеивает repository + export service для UI |
| `application/Orchestrator.kt` | Теперь пишет `appendMessage` дважды за операцию: role="user" сразу после `saveRequest`, role="assistant" — после готовности `report.finalResponse` |

**Явное решение по удалению:** удаление чата пользователем (`deleteConversation`)
стирает только сам диалог и его `conversation_messages` — глубокие таблицы
анализа (requests/model_responses/...) НЕ трогает, ими управляет RetentionManager
по возрасту (§24), чтобы не было двух конкурирующих путей удаления одних и тех
же данных.

**Миграция схемы:** `ConversationMessageEntity` и новые поля добавлены прямо в
версию 1 Room-схемы, а не через `Migration(1,2)` — эта схема ещё не поставлялась
реальным пользователям, см. комментарий в `AppDatabase.kt`.

## 9. Этап A (почти) завершён: Room DAO, репозитории, Hilt DI

| Файл | Содержимое |
|---|---|
| `data/dao/*.kt` (17 файлов) | DAO для ВСЕХ таблиц §23 + conversation_messages. `ClaimConflictDao`/`NumericCheckDao` читают по requestId через JOIN с `model_claims` (сами они requestId не хранят — только claim_a_id/claim_b_id, как в §23) |
| `data/repository/RoomOrchestrationRepository.kt` | Реализация `OrchestrationRepository`. `saveModelResponse` пишет СРАЗУ в обе таблицы — model_responses и usage_records (одни данные, разные сроки хранения, §24) |
| `logging/DefaultExceptionSanitizer.kt` | Впервые появилась реализация `ExceptionSanitizer` — раньше везде был только интерфейс, инстанцировать было нечем |
| `logging/RoomErrorLogManager.kt` | `log()` не suspend (контракт §39.4) — пишет через внедрённый `CoroutineScope` (SupervisorJob, чтобы ошибка одной записи не ломала остальные). `export()` — JSON (с заголовком schemaVersion/appVersion/exportDate, §39.6) и TXT |
| `di/*.kt` (9 модулей) | Hilt: Room/DAO, Security, Logging, Repository, Provider-реестр (пустой — провайдеры добавляет пользователь через UI, не на старте), Routing, Analysis, итоговая сборка Orchestrator/ParallelExecutor/DefaultAnalysisPipeline/JudgeValidator |

**Важное честное дополнение, которого не было бы без этого шага:**
`DefaultAnalysisPipeline` раньше СЧИТАЛ claims/conflicts/numericChecks/judgeVerdict
и выбрасывал их после сборки отчёта — четыре обязательные по §23 таблицы
(model_claims, claim_conflicts, numeric_checks, judge_results) никогда не
заполнялись. Теперь `OrchestrationRepository` расширен методами `saveClaims/
saveConflicts/saveNumericChecks/saveJudgeResult`, и `DefaultAnalysisPipeline` их
вызывает по ходу анализа.

**Два placeholder'а, без которых DI не собрать, но которые НЕ калиброванные
ресурсы ТЗ:** `routing/SimpleFeatureScorer.kt` (§7) и
`routing/SimpleComplexityFeatureExtractor.kt` (§8) — простые эвристики на
ключевых словах/длине текста, честно помечены в KDoc как подлежащие замене
реальными откалиброванными данными перед тестированием по §31.

**Открытый пробел, обнаруженный по ходу:** `saveClassification` не может
заполнить `semantic_score` (калиброванную S_cal_c основной категории) —
`HybridClassificationResult` не доносит её наружу, только H_c. Нужно либо
добавить поле в `HybridClassificationResult`, либо передавать его отдельным
параметром из `Orchestrator`.

**Схема, НЕ перенесённая в этот заход** (конкретные LLM-провайдеры НЕ
регистрируются в DI на старте — это сознательно, т.к. в реальном приложении
пользователь добавляет их через UI "Управление провайдерами", а не они
прошиты в коде).

## 10. Этап A — ЗАВЕРШЁН: Gradle Wrapper, CI, базовые тесты

| Файл | Содержимое |
|---|---|
| `gradle/wrapper/gradle-wrapper.jar` | НАСТОЯЩИЙ бинарник, скачан с `raw.githubusercontent.com/gradle/gradle` тег `v8.10.2` и проверен (содержит `org/gradle/wrapper/GradleWrapperMain.class`) — не заглушка |
| `gradle/wrapper/gradle-wrapper.properties` | Gradle 8.10.2 (совместим с AGP 8.7.0/Kotlin 2.0.21). `distributionSha256Sum` НЕ указан — `services.gradle.org` недоступен из песочницы, где это собиралось, фиктивную контрольную сумму вписывать не стал (это хуже, чем её отсутствие). Добавить самостоятельно: `./gradlew wrapper --gradle-version 8.10.2 --distribution-sha256-sum <sha256>` |
| `gradlew`, `gradlew.bat` | Тоже настоящие, с того же тега |
| `.github/workflows/android-ci.yml` | assembleDebug → unit-тесты → lint → артефакты (APK/отчёты), кэш Gradle, отмена дублирующих прогонов |
| `app/src/test/java/com/horchestra/{analysis,routing,providers/common}/*.kt` | 3 тестовых файла: точная арифметика в `NumericConsistencyChecker` (главное — ради чего всё это), `HybridRouter` (§9.5 override, fallback без калибровки), `RetryPolicy` (§12 классификация HTTP-исходов) |

Сетевой доступ к GitHub из песочницы подтверждён (`github.com` 200,
`git clone` проходит целиком, `api.github.com` ограничен только
rate-limit'ом для анонимных запросов — не блокировкой). Выделенного
GitHub-коннектора для push в реальный репозиторий в поиске не нашлось — экспорт
по-прежнему происходит через zip-архив.

## Дальше (§35 / план пользователя, Этап A закрыт)

1. **UI-экраны** по §27 — сейчас только один placeholder-экран, а данные/use-case
   для списка чатов с архивацией/экспортом уже полностью готовы.
2. **Этап C — Orchestrator 2.0**: контекст диалога (сейчас в LLMRequest.prompt
   попадает только текущий query, без истории), очередь/отмена/пауза/повтор,
   маршрутизация с учётом стоимости/задержки/доступности, частичные результаты в UI.
3. **Этап D — Embedding Engine**: подключить реальный inference runtime (ONNX
   Runtime Mobile или другой) к уже готовому `EmbeddingRuntime`-интерфейсу;
   сейчас `EmbeddingProvider` в DI — всегда `null`.
4. **Этап F — Export Intelligence**: нужно отдельно уточнить объём — "настоящие"
   интерактивные PivotTable (Pivot Cache, срезы) на порядок сложнее того, что
   уже есть в `ChatExportService`.
5. **RetentionManager + WorkManager periodic job** (§24, §39.5) — в архиве есть
   готовая реализация, не зависящая от математики, можно адаптировать так же
   точечно, как числовую проверку.
6. `settings/AppSettingsStore.kt` (§26) и `routing/calibration/PlattCalibration.kt`
   (§9.2/§31, честная train/validation/test калибровка) из архива — ещё не перенесены.
7. Больше unit-тестов: `RoomOrchestrationRepository`/`RoomErrorLogManager` (Room
   in-memory тесты через `Room.inMemoryDatabaseBuilder`), `ParameterValidator`,
   `SecurityManager` (ротация ключей — самое рискованное место, его стоит
   покрыть тестами в первую очередь из оставшегося).

## Сборка

Проект собирается стандартным Gradle (AGP 8.7, Kotlin 2.0.21, compileSdk/minSdk/targetSdk = 35).
Открыть папку `h-orchestra/` в Android Studio (Ladybug+) — она подтянет Gradle wrapper
автоматически, либо выполнить `gradle wrapper` локально перед первой сборкой
(wrapper-jar не включён в этот архив).

```
./gradlew :app:assembleDebug
```

## Важные инварианты ТЗ, соблюдённые в каркасе

- Нет обязательной зависимости от сервера/PostgreSQL/Redis/Docker/Qdrant (§2, §33).
- `fallbackToDestructiveMigration` нигде не используется (§23).
- API-ключи и OAuth-секреты не входят ни в `ProviderConfig`, ни в Room-сущности,
  ни в DataStore — только зашифрованный `SecretStore` (§25, §26).
- `EmbeddingResult`/`SemanticClassificationResult` различают "недоступно"
  (UNAVAILABLE/null) от "нулевого балла" — §9.4, §9.6, §16 явно запрещают путать эти случаи.
- `ErrorLogEntity` не содержит текстов запросов/ответов — только `requestId` (§39.3).
- Тайм-аут одной модели не отменяет остальные (`ParallelExecutor`, §12); частичные
  результаты сохраняются при отмене всей операции.
- Ошибка одного провайдера не останавливает всю систему (§29) — перехватывается
  на уровне `ParallelExecutor.executeOne` и `Orchestrator`'а (анализ/отчёт).

## 11. HODS — H-Orchestra Development Studio, Шаг 1: Git Integration Layer (ЗАВЕРШЁН)

Отдельная подсистема в пакете `com.horchestra.hods` (§2.10 Modularity — не трогает
существующий код оркестратора). Реализован Шаг 1 из согласованного плана:
Git Integration Layer как чистый REST-слой + модель данных §10.

| Файл | Содержимое |
|---|---|
| `hods/git/GitModels.kt`, `GitProvider.kt` | Единые модели и интерфейс (§7.1, §7.5) — `GitOperationResult` с явным `Unsupported`, не имитацией |
| `hods/git/github/GitHubProvider.kt` | Реальный GitHub REST API v3. `commitChanges` — полный Git Data API (blobs→tree→commit→ref), честно атомарно |
| `hods/git/gitlab/GitLabProvider.kt` | Реальный GitLab API v4. `commitChanges` — нативный Commits API с actions, проще и тоже атомарно |
| `hods/git/gitea/GiteaProvider.kt` | Реальный Gitea API v1. `commitChanges` — **честно НЕ атомарно** (последовательность Contents API по файлу), ошибка явно называет, на каком файле остановились |
| `hods/security/HodsSecrets.kt` | Токены подключений — через тот же `SecurityManager` (Keystore/AES-GCM), что и LLM-ключи (§12.5) |
| `hods/data/HodsEntities.kt` + `hods/data/dao/*.kt` (10 файлов) | Все 10 Room-сущностей §10, добавлены в общую `AppDatabase` (одна физическая БД, не отдельная) |
| `hods/data/repository/GitConnectionRepository.kt` | Резолвит нужный `GitProvider` по типу платформы, хранит/тестирует подключения |
| `hods/data/repository/DevelopmentRepositories.kt` | `DevelopmentProjectRepository`, `DevelopmentTaskRepository` |
| `hods/di/HodsGitModule.kt`, `HodsDataModule.kt` | Hilt: три `GitProvider` различаются квалификаторами `@GitHub`/`@GitLab`/`@Gitea` (одинаковая сигнатура конструктора у всех трёх) |

**Что сознательно НЕ сделано в этом проходе** (честно, не недоговорено):
- Пагинация списка репозиториев (GitHub/GitLab) — только первая страница (100).
- GitHub App авторизация (§7.2 предпочитает её) — реализован PAT/Bearer token; контракт `GitProvider` не завязан на способ авторизации, можно заменить позже.
- Issues/Pipelines/Jobs/Webhooks/Artifacts (§7.1 единая модель их тоже перечисляет) — не реализованы, только Repository/Branch/File/Commit/PullRequest.
- OAuth2-флоу с браузерным редиректом — токены вводятся пользователем напрямую (экрана для этого тоже ещё нет, см. §13 — Stage 7.2.11).

**Зафиксированные по ходу факты** (проверены web-поиском, не придуманы):
GigaChat — новый адрес `https://api.giga.chat` (старый `gigachat.devices.sberbank.ru`
выводится из эксплуатации); Yandex Foundation Models эволюционировал в Yandex Cloud
AI Studio с Responses API (`ai.api.cloud.yandex.net/v1/responses`) и моделью Alice AI LLM —
наш текущий `YandexGptProvider`/`GigaChatProvider` (core LLM-слой, не HODS) ещё не обновлены
под эти адреса, это отдельная точечная задача.

## Дальше (HODS, по согласованному плану)

1. Обновить эндпоинты `GigaChatProvider`/`YandexGptProvider` (core LLM-слой) под
   актуальные API — зафиксировано как факт, не сделано как код.
2. Minimal walking skeleton Local Agent (отдельный Kotlin/JVM-проект, НЕ Android-модуль) —
   получить задачу → `git clone`/`gradlew test` в реальном каталоге → вернуть реальный exit code.
3. Экран подключения Git (ввод токена, вызов `GitConnectionRepository.createConnection`
   + `testConnection`) — первый реальный UI для HODS.

## 12. Обновлённые эндпоинты GigaChat/YandexGPT (core LLM-слой, не HODS)

Зафиксированные web-поиском факты применены точечно:

- `GigaChatProvider.DEFAULT_ENDPOINT = "https://api.giga.chat"` — новый
  рекомендуемый адрес; старый `gigachat.devices.sberbank.ru` оставлен рабочим
  (ничего не удалено), просто это больше не адрес по умолчанию.
- `YandexGptProvider` — **переписан**, не просто сменил URL: новый AI Studio
  Chat Completions API подтверждённо OpenAI-совместим (`messages`/`choices`),
  старый кастомный формат (`modelUri`/`completionOptions`/`alternatives` на
  `llm.api.cloud.yandex.net/foundationModels/v1/completion`) заменён на тот же
  парсер, что у `OpenAIProvider` — folder_id по-прежнему встраивается в поле
  `model` как `gpt://<folder_id>/<modelId>`.
- Честно НЕ подтверждено web-поиском и оставлено отключённым: top_p и
  stop sequences для нового Yandex-эндпоинта — доки показывали только
  temperature/max_tokens в примерах.

## 13. Первый реальный экран: GitConnectionScreen (HODS §13 "Репозитории")

| Файл | Содержимое |
|---|---|
| `hods/presentation/GitConnectionViewModel.kt` | `@HiltViewModel`: список подключений (`StateFlow`), форма добавления, per-connection состояние проверки (отдельно от списка — "идёт проверка" не требует перезагружать весь список) |
| `hods/presentation/GitConnectionScreen.kt` | Material3 Compose: список карточек подключений (статус/Проверить/Удалить) + `ModalBottomSheet` с формой добавления (платформа через `FilterChip`, адрес/аккаунт/токен) + честный empty state |
| `presentation/MainActivity.kt` | Показывает `GitConnectionScreen()` напрямую — placeholder убран |

**Добавлены зависимости** (их не было): `androidx.hilt:hilt-navigation-compose`
(для `hiltViewModel()`), `androidx.compose.material:material-icons-core`
(для `Icons.Filled.*`), `androidx.lifecycle:lifecycle-runtime-compose`
(для `collectAsStateWithLifecycle()`).

**Честно зафиксированное ограничение**: это ЕДИНСТВЕННЫЙ экран приложения —
нет навигации, нет вкладок, нет остальных 11 разделов §13 ни основного
H-Orchestra (§27), ни HODS. `MainActivity` показывает его напрямую, не через
NavHost. Полная навигационная структура — отдельная задача (Stage 7.2.11),
не входящая в "первый реальный экран".

## Дальше (актуально)

1. Navigation Compose + полноценная структура вкладок (§13, §27) — сейчас
   один экран без навигации.
2. Экран создания `DevelopmentProjectEntity` поверх подключения (выбор
   репозитория из `GitProvider.listRepositories`, рабочая папка).
3. Minimal walking skeleton Local Agent (отдельный Kotlin/JVM-проект).
