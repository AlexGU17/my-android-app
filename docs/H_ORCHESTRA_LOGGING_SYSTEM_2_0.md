# H-Orchestra Logging System 2.0
## Инженерный этап: единое комплексное логирование H-Orchestra Core + HODS

**Статус:** этапы A–B реализованы; интеграция Core/HODS, диагностика и retention расширены. Central Logging Manager подключён к Orchestrator и ParallelExecutor. HODS получил наследование `operation_id` задач, `HodsAuthorizationGate` с durable audit для Git-подключений и обязательным подтверждением перед Git write (`create_branch`, `commit_changes`, `create_pull_request`), `LoggingGitProvider` для GitHub/GitLab/Gitea и `HodsExecutionRecorder` для Code Changes/Build/Test. `createTaskFromOperation(OperationContext)` обеспечивает передачу Core operation ID; дочерние задачи наследуют ID родителя. Room schema — версия 5; миграции 2→3, 3→4 и 4→5 сохраняют `error_logs` и `agent_audit`. Diagnostics UI показывает единый поток и поиск по operation_id; JSON/TXT/ZIP включают канонические события, ZIP — сводки операций. Retention worker удаляет устаревшие события и применяет общий лимит размера с приоритетом уровней, сохраняя CRITICAL/AUTHORIZATION/SECURITY даже при превышении лимита. Добавлены тесты для HODS audit/security, code/build/test correlation, миграции 2→5, retention, JSON/TXT и ZIP. **Текущий результат дополнительного шага:** `OrchestrationResult` возвращает исходный `OperationContext`; `ChatWorkspaceViewModel` сохраняет контекст последней Core-операции и предоставляет явный `createHodsTaskFromLastOperation(...)`; `CreateHodsTaskFromCoreUseCase` проверяет проект/родительскую задачу и создаёт HODS-задачу с тем же `operation_id`. Для legacy parent без ID теперь наследуется Core ID, а родитель из другой операции отклоняется. Добавлены тесты успешного handoff, запрета чужой операции и backfill legacy parent; добавлены проверки rollback записей Build/Test при ошибке канонического события. **Остаются:** реальные Code/Build/Test execution producers и точки запуска/выбора/остановки агентов отсутствуют в текущем дереве проекта; `HodsExecutionRecorder` пока не может быть подключён к отсутствующему runtime. Также остаются agent action authorization points и workspace/snapshot recovery. Локальная компиляция и тесты не выполнялись: в рабочем окружении нет checkout проекта, Gradle/Android SDK и доступа к GitHub по сети; CI не запускался.  
**Базовая ветка:** `integration/h-orchestra-unified-2026-12-10`.  
**Рабочая ветка:** `feature/h-orchestra-logging-system-2.0`.  
**Ограничение CI:** не запускать новый CI до завершения реализации объёма этапа и добавления архитектурных и интеграционных тестов.  
**Совместимость:** сохранить существующие `ErrorLogManager`, `RoomErrorLogManager`, таблицу `error_logs`, экран диагностики и текущие сценарии JSON/TXT/ZIP экспорта. Не выполнять переписывание существующей подсистемы с нуля.

---

## 1. Цель и границы

Создать самостоятельную системную подсистему H-Orchestra Logging System, общую для Core и HODS. Она должна обеспечивать единый контракт событий, сквозную идентификацию операции через обязательный `operation_id`, нормализацию, корреляцию, фильтрацию, санитизацию, маршрутизацию, локальное хранение, ротацию, поиск и экспорт.

Подсистема не заменяет бизнес-аудит HODS произвольными текстовыми логами. Она объединяет события выполнения и аудита в общий поток с сохранением специализированных полей аудита и совместимости существующих DAO.

### Входит в объём

- H-Orchestra Core: Orchestrator, ParallelExecutor, провайдеры LLM, Embedding Engine, Routing/Analysis, Chat Workspace.
- HODS: проекты, задачи, агенты, Build/Test, Git Operations, Code Changes, Authorization Audit.
- Единый контракт события и контекст операции.
- Central Logging Manager и специализированные внутренние движки обработки.
- Единое локальное хранилище событий и операций на базе Room.
- Единый поиск, экран диагностики и экспорт.
- Миграция существующих точек регистрации без потери записей.

### Не входит в объём

- Передача журналов во внешнее облако или сторонний сервис.
- Запись полного текста пользовательских запросов/ответов, исходного кода, HTTP body, заголовков авторизации, токенов, паролей и секретов.
- Создание отдельного несовместимого логгера в каждом модуле.
- Удаление или деструктивная замена существующих таблиц.

---

## 2. Архитектурный принцип

Поток событий:

```text
Core sources ─┐
              ├─> Common LogEvent contract
HODS sources ─┘             |
                            v
                  CentralLoggingManager
                   | normalize
                   | correlate
                   | filter
                   | sanitize
                   | route
                   v
                 Room storage
          Events / Operations / Audit
                   |
             ┌─────┴──────┐
             v            v
       Diagnostics UI   Export Engine
       Unified Search   JSON / TXT / ZIP
```

Все источники вызывают общий контракт. Источники не пишут напрямую в таблицы и не формируют собственные несовместимые схемы. Существующий `RoomErrorLogManager` сохраняется как совместимый persistence-компонент/адаптер для старого интерфейса; новый центральный менеджер координирует полный pipeline и делегирует ему совместимые операции до завершения миграции.

---

## 3. Общий контракт события

Создать типизированную модель `LogEvent` (имя файла/пакета уточнить при реализации), версионируемую независимо от Room entity.

### Обязательные поля

| Поле | Тип / правило | Назначение |
|---|---|---|
| `event_id` | UUID, уникальный | Идентификатор события |
| `operation_id` | UUID, NOT NULL | Сквозной идентификатор операции |
| `timestamp` | epoch millis UTC | Время возникновения события |
| `level` | DEBUG/INFO/WARNING/ERROR/CRITICAL | Серьёзность |
| `category` | enum/string из контролируемого набора | Тип события |
| `component` | стабильный идентификатор компонента | Источник |
| `event_name` | стабильный код события | Машиночитаемый тип |
| `message` | безопасное краткое описание | Человекочитаемое описание |
| `status` | STARTED/SUCCESS/FAILED/CANCELLED/REJECTED/INFO | Результат/состояние |

### Контекстные и корреляционные поля

- `parent_event_id` — родительское событие, если применимо.
- `trace_id`, `span_id` — трассировочная корреляция для вложенных/параллельных этапов.
- `request_id`, `conversation_id`, `task_id`, `project_id`, `agent_id`.
- `provider_id`, `model_id`, `build_id`, `test_execution_id`, `git_operation_id`.
- `duration_ms`, `error_code`, `exception_class`, `operation_stage`.
- `schema_version`, `attributes_json` — только структурированные разрешённые атрибуты.

Контракт должен иметь фабрики/валидаторы, запрещающие создание события без непустого `operation_id`, `event_id`, `component`, `event_name` и времени. Событие без пользовательского запроса также обязано иметь идентификатор фоновой/системной операции.

### Категории

Минимальный закрытый перечень: `LIFECYCLE`, `PROVIDER`, `NETWORK`, `ROUTING`, `EMBEDDING`, `ANALYSIS`, `CHAT`, `HODS_TASK`, `AGENT`, `BUILD`, `TEST`, `GIT`, `CODE_CHANGE`, `AUTHORIZATION`, `STORAGE`, `SECURITY`, `DIAGNOSTICS`.

Неизвестные категории нормализуются в `OTHER`, сохраняя исходный безопасный код в атрибутах.

---

## 4. Сквозной operation_id и корреляция

### Правила жизненного цикла

1. Верхнеуровневая пользовательская или системная операция создаёт один `operation_id`.
2. Идентификатор помещается в неизменяемый `OperationContext` и передаётся явно через границы модулей/слоёв.
3. Вложенные этапы и параллельные задачи наследуют тот же `operation_id`; для них создаются отдельные `event_id` и при необходимости `span_id`.
4. Повторный запрос/попытка внутри одной логической операции сохраняет `operation_id`, но получает собственный `request_id`/номер попытки.
5. HODS-задача, запущенная из Core, получает тот же `operation_id`. Самостоятельная HODS-задача создаёт собственный идентификатор.
6. Завершение операции фиксируется терминальным событием и обновлением записи `operations`.
7. Ошибка/отмена не должны терять уже созданный идентификатор.

Не использовать `request_id` как замену `operation_id`. Не генерировать новый `operation_id` в провайдерах, агентах, исполнителях или отдельных DAO.

### Минимальные сквозные цепочки

**Core:** Chat Workspace → Orchestrator → Routing → ParallelExecutor → LLM Provider / Embedding → Analysis → persistence/result.

**HODS:** Project → Task → Agent → Authorization decision → Code Change → Build → Test → Git operation → Task result.

Если операция пересекает Core и HODS, все связанные события должны быть доступны одним поиском по `operation_id`.

---

## 5. Central Logging Manager

Создать интерфейс и singleton-реализацию `CentralLoggingManager`. Центральный менеджер — единственная точка входа для публикации событий из Core и HODS. Начальная реализация находится в `logging/CentralLoggingManager.kt`: выполняет нормализацию полей, сериализацию атрибутов, корреляцию и обновление сводки операции, фильтрацию по уровню/категории/компоненту, санитизацию значений и маршрутизацию принятых событий в канонический Room DAO. Пока не подключена ко всем источникам Core/HODS.

Обязательные внутренние компоненты:

1. **Event Normalizer** — валидация, нормализация уровней, категорий, кодов и атрибутов; добавление schema version.
2. **Correlation Engine** — связывание с `operation_id`, parent event, trace/span и доменными ID; отклонение/карантин событий без обязательной корреляции.
3. **Filtering Engine** — уровни, категории, компоненты, политика шума и правила обязательного сохранения аудита.
4. **Sanitization Engine** — очистка сообщений, исключений, stack summary и атрибутов до записи.
5. **Routing Engine** — маршрутизация в единое хранилище и, при необходимости, в специализированные проекции/аудит; не создавать отдельные независимые журналы.
6. **Retention/Rotation Manager** — срок хранения, лимит объёма, приоритеты, ротация и защита критических аудиторских событий.

Публичный контракт должен предоставлять:
- неблокирующую регистрацию для обычных диагностических событий;
- suspend-операцию durable-записи для критических событий аудита/безопасности;
- запрос событий по фильтрам и по `operation_id`;
- чтение сводки операции;
- безопасный экспорт.

Сбой записи диагностического события не должен аварийно завершать Core/HODS. Ошибка durable-записи критического аудита должна быть явно возвращена вызывающему коду; решение о продолжении защищённой операции принимается политикой безопасности, а не скрывается логгером.

---

## 6. Хранение и миграция Room

Добавить единое хранилище событий и операций, не удаляя существующие данные.

### Целевые сущности

- `log_events` — канонический поток событий Core + HODS; сущность и DAO добавлены.
- `log_operations` — начало, завершение, статус и безопасная сводка операции; сущность и DAO добавлены.
- Room schema повышена до версии 5; добавлены non-destructive `MIGRATION_2_3` (таблицы/индексы), `MIGRATION_3_4` (operation_id/event_id для HODS tasks/audit) и `MIGRATION_4_5` (parent_operation_id для событий). Старые `error_logs` и `agent_audit` не удаляются и не пересоздаются.
- `log_event_links` (или эквивалентная индексируемая связь) — только если связь parent/child не покрывается полями события и запросы требуют отдельной таблицы.
- `error_logs` — сохранить как legacy-совместимость/проекцию на период миграции.
- `agent_audit` — сохранить специализированные поля аудита и совместимость существующих DAO; каждая запись должна иметь ссылку на каноническое событие и тот же `operation_id`.

### Индексы

Минимум:
- уникальный индекс `event_id`;
- `operation_id + timestamp`;
- `timestamp + level`;
- `category + timestamp`;
- `component + timestamp`;
- индексы доменных ID: `task_id`, `project_id`, `agent_id`, `request_id`.

### Миграции

- Только non-destructive Room migrations.
- Существующие `error_logs` и `agent_audit` не очищать.
- Старые записи допускают отсутствие исторического `operation_id`; для них создать детерминированный legacy operation ID на этапе миграции/чтения, явно помеченный как legacy и не смешиваемый с реальными новыми ID.
- Новые события без `operation_id` в БД не допускаются.
- Не выполнять массовую миграцию текста ошибок в события, если это приводит к потере данных или некорректной семантике. Миграция должна быть идемпотентной.

---

## 7. Подключение источников

### Core

Подключить общий контракт и передавать `OperationContext` в:
- ChatWorkspaceViewModel и жизненный цикл пользовательской операции;
- Orchestrator и все этапы routing/analysis;
- ParallelExecutor, включая параллельные результаты, timeout/cancellation/retry;
- все LLM providers и сетевые/OAuth этапы;
- Embedding Engine и локальную загрузку/инференс;
- операции сохранения и восстановления данных.

Существующие вызовы `ErrorLogManager.log` не удалять одномоментно: добавить совместимый адаптер, затем переводить источники по одному, чтобы не потерять диагностические события.

### HODS

Подключить общий менеджер к:
- [x] созданию/изменению статуса/назначению агента HODS-задач;
- [ ] запуску, выбору и остановке агентов;
- [x] решениям авторизации Git connection create/test/delete через `HodsAuthorizationGate` и durable `HodsAuditLogger`;
- [x] предоставить транзакционный recorder для Code Changes и проверки статуса;
- [x] предоставить транзакционный recorder для Build/Test;
- [x] Git connect/test/delete и GitHub/GitLab/Gitea API-операции через `LoggingGitProvider`;
- [ ] подключить реальные Code/Build/Test producers и будущие agent action authorization points;
- [ ] восстановлению workspace/snapshot.

Для событий авторизации и аудита использовать durable-запись. `AgentAuditEntity` сохраняет специфические поля, но запись должна быть связана с каноническим `LogEvent` и общим `operation_id`.

---

## 8. Безопасность и санитизация

Принцип — allowlist структурированных атрибутов и минимизация данных до помещения события в pipeline.

Запрещено по умолчанию сохранять:
- API keys, OAuth access/refresh tokens, passwords, cookies, Authorization headers;
- сырые HTTP request/response body;
- полные prompt/ответы моделей и пользовательские сообщения;
- исходный код, полный diff и содержимое файлов;
- приватные ключи, содержимое Keystore и конфигурационные секреты.

Разрешены стабильные коды ошибок, HTTP status, безопасные server codes, названия этапов, длительность, число попыток, идентификаторы сущностей и ограниченные summary без секретов.

Санитизация выполняется до persistence и повторно при экспорте. Тесты должны использовать canary secrets и проверять отсутствие исходных значений в БД, UI и архиве. Ошибка санитизации не должна приводить к записи исходного значения.

---

## 9. Diagnostics UI и Unified Search

Сохранить существующий экран диагностики и расширить его:
- вкладки/фильтры Core, HODS, Все события;
- поиск по `operation_id`;
- фильтры по периоду, level, category, component, status, provider, task, agent;
- хронологическая лента событий операции;
- отображение связей parent/child и длительности этапов;
- отдельное представление критических событий аудита;
- безопасная сводка операции без секретов и содержимого запросов.

Существующие фильтры, очистка и настройки хранения не должны регрессировать. Очистка пользовательского диагностического журнала не должна незаметно удалять обязательные аудиторские записи; для аудита — отдельная политика и права.

---

## 10. Экспорт

Сохранить JSON и TXT, расширить их до общего потока событий. ZIP должен включать:
- manifest с версией схемы/приложения и временем экспорта;
- выбранные события Core + HODS;
- сводку операций;
- безопасные связи корреляции;
- минимальные метаданные среды;
- описание применённых фильтров и периода.

Экспорт по `operation_id` должен включать все события обеих подсистем. Форматы версионируются; экспорт не содержит секреты, prompts, responses, raw HTTP body, исходный код и приватные данные.

---

## 11. Ротация и retention

Сохранить текущие настройки срока и максимального объёма, но распространить политику на единое хранилище.

- Обычные DEBUG/INFO удаляются первыми, затем WARNING/ERROR.
- CRITICAL не удаляется автоматической age/size-ротацией.
- События категорий AUTHORIZATION и SECURITY не удаляются общей retention-политикой.
- При превышении лимита только защищёнными записями допустимо превышение maxBytes: сохранность критического аудита важнее жёсткого лимита.
- События одной операции не должны становиться бессвязными без явной маркировки частичной истории.
- Ротация пакетная, транзакционная и идемпотентная.
- Ошибка обслуживания фиксируется безопасно и не запускает бесконечный цикл повторов.
- Размер оценивается по сериализованным данным/фактическому объёму с документированной погрешностью.

---

## 12. План реализации и контрольные точки

### Этап A — контракт и модель операций
- Ввести `OperationId`, `OperationContext`, `LogEvent`, enums категорий/статусов.
- Добавить фабрики/валидацию обязательных полей.
- Определить правила наследования operation ID и фоновых операций.
- Не менять существующие точки записи до готовности адаптера.

### Этап B — хранилище и центральный pipeline
- [x] Добавить Room entities/DAO и non-destructive migrations 2→3, 3→4 и 4→5.
- [x] Добавить первую реализацию Normalizer, Correlation, Filtering, Sanitization, Routing.
- [x] Зарегистрировать `CentralLoggingManager` как singleton через Hilt.
- [x] Сохранить `RoomErrorLogManager`, `error_logs`, `agent_audit` и существующий интерфейс без изменений.
- [x] Добавить Robolectric-тест миграции Room 2→5 с проверкой сохранения legacy `error_logs`/`agent_audit`.
- [x] Добавить тесты retention: истечение срока, сохранение CRITICAL и AUTHORIZATION.
- [x] Добавить тесты JSON/TXT formatter и ZIP состава экспорта.
- [x] Добавить тест fail-closed для authorization при сбое durable audit.
- [ ] Выполнить локальную компиляцию и прогнать все тесты.
- [x] Подключить Orchestrator и ParallelExecutor к центральному pipeline; `operation_id` отделён от `request_id`; ParallelExecutor публикует результаты провайдеров SUCCESS/ERROR/CANCELLED.
- [x] Добавить HODS task operation_id и события жизненного цикла задач.
- [x] Добавить durable HODS audit bridge для записи канонического события и `agent_audit` в одной Room-транзакции.
- [x] Подключить доступные user-confirmed Git connection authorization decisions к `HodsAuditLogger`.
- [x] Заблокировать Git write без `authorizedWriteAction` с точным идентификатором действия; подтверждение и durable audit выполняются до вызова Git provider.
- [x] Обернуть GitHub/GitLab/Gitea API providers для регистрации Git operations.
- [x] Добавить `HodsExecutionRecorder` для транзакционной записи Code Changes/Build/Test вместе с canonical event.
- [ ] Подключить recorder ко всем фактическим producers Code/Build/Test и gate ко всем agent action authorization points (такие runtime call sites пока отсутствуют в текущем дереве).
- [x] Добавить начальный Robolectric-тест атомарной связки `agent_audit` + `log_events`.
- [x] Добавить `createTaskFromOperation(OperationContext)` для передачи Core operation_id и наследование operation_id дочерними HODS-задачами.
- [ ] Подключить этот bridge из реального Core→HODS use case; такого use case пока нет в текущем дереве.
- [ ] Завершить интеграцию всех фактических источников Core/HODS и проверить отсутствие обходных прямых записей в legacy DAO.

### Этап C — интеграция Core
- Перевести пользовательскую операцию, Orchestrator, ParallelExecutor, providers, embedding, routing/analysis на единый контекст.
- Проверить параллелизм, retry, timeout, cancellation и восстановление после процесса.

### Этап D — интеграция HODS
- Передать operation ID через Project/Task/Agent/Build/Test/Git.
- Связать Agent Audit с каноническим событием.
- Сделать durable запись критических решений авторизации.

### Этап E — UI, поиск, экспорт, retention
- [x] Расширить существующий Diagnostics UI без удаления legacy журнала ошибок.
- [x] Добавить Unified Search по operation_id, периоду, level, component и provider.
- [x] Обновить JSON/TXT/ZIP для канонических событий; ZIP содержит operations.json.
- [x] Распространить retention/rotation на `log_events` и `log_operations`, применяя единый лимит размера к legacy и canonical журналам и защищая CRITICAL/AUTHORIZATION/SECURITY.

### Этап F — тестирование и приёмка
- Добавить архитектурные, unit, Room migration, integration и security tests.
- Проверить все критерии раздела 13.
- Только после завершения A–F и локальной проверки изменений разрешить отдельный CI-запуск.

---

## 13. Критерии приёмки

Этап считается завершённым только при выполнении всех пунктов:

1. Core и HODS используют один `LogEvent` contract и один `CentralLoggingManager`.
2. Все новые события имеют валидный `operation_id`; отсутствие ID невозможно для новых записей.
3. Одна сквозная операция Core→HODS имеет одинаковый `operation_id` во всех её событиях.
4. Параллельные ветви сохраняют общий operation ID и различимые span/event IDs.
5. Поиск по operation ID возвращает полную хронологию Core + HODS.
6. Существующие `error_logs`, `agent_audit`, Diagnostics UI и экспорт не теряют совместимость/данные.
7. Room migration проходит с сохранением прежних записей.
8. Секреты и запрещённые payload не обнаруживаются в БД, UI, JSON/TXT/ZIP.
9. Критические события аудита durable-записываются и не теряются при штатном завершении процесса.
10. Обычная ошибка логирования не валит Core/HODS; ошибка durable audit явно обрабатывается.
11. Ротация соблюдает лимиты и приоритеты, не удаляет критический аудит по общей политике.
12. Экспорт операции включает оба контура и manifest с версией схемы.
13. Тесты проверяют нормализацию, корреляцию, фильтрацию, санитизацию, маршрутизацию, миграцию, ротацию, экспорт и отказоустойчивость.

### Обязательные архитектурные и интеграционные тесты

- `CoreAndHodsShareSingleEventContractTest`
- `OperationIdPropagatesAcrossCorePipelineTest`
- `OperationIdPropagatesAcrossHodsTaskLifecycleTest`
- `CoreToHodsOperationCorrelationTest`
- `ParallelBranchesKeepSameOperationIdTest`
- `MissingOperationIdIsRejectedForNewEventsTest`
- `UnifiedSearchReturnsChronologicalOperationEventsTest`
- `LegacyErrorLogsRemainReadableAfterMigrationTest` (включён в `LoggingRoomMigrationTest`)
- `AgentAuditLinksToCanonicalLogEventTest` (включён в `HodsAuditLoggerTest`)
- `SecretsAreAbsentFromDatabaseAndAllExportsTest`
- `CriticalAuditWriteIsDurableTest`
- `LoggingFailureDoesNotCrashNonCriticalCoreFlowTest`
- `RetentionPreservesCriticalAuditEventsTest`
- `UnifiedOperationExportContainsCoreAndHodsEventsTest` (formatter/ZIP tests добавлены; полный end-to-end export test ещё требуется)

---

## 14. Definition of Done

- Реализованы этапы A–F.
- Все перечисленные тесты добавлены и проходят локально.
- Существующие тесты логирования и диагностики не регрессировали.
- Room migration проверена на базе с legacy `error_logs` и `agent_audit`.
- Документация архитектуры, схемы события, operation lifecycle, политики безопасности и экспорта обновлена.
- Изменения просмотрены на предмет прямой записи источников в legacy DAO и обхода Central Logging Manager.
- До выполнения этих условий CI не запускать.
