# План сборки и приёмки единого H-Orchestra APK

## Целевые параметры

- applicationId: `app.horchestra` (не менять).
- namespace: `app.horchestra`.
- minSdk/targetSdk: 35 на начальном этапе.
- Java/Kotlin target: 17.
- Основной формат поставки: APK.
- CI: GitHub Actions в integration-ветке.

## Контрольные точки

### Gate 0 — исходная база
- Зафиксировать SHA базовой ветки.
- Убедиться, что интеграционная ветка создана от `build/h-orchestra-apk-2026-12-10`.
- Зафиксировать исходный успешный/неуспешный CI статус.

### Gate 1 — сборочная конфигурация
- Сверить Gradle Wrapper, AGP, Kotlin, Compose, KSP и Hilt.
- Не копировать build-файлы skeleton целиком.
- Проверить Manifest, namespace и applicationId.
- Выполнить assembleDebug и unit tests.

### Gate 2 — data/security
- Проверить Room schema export и миграции.
- Проверить импорт старой истории.
- Проверить Keystore encrypt/decrypt, key rotation, потерю ключа и ошибки записи.

### Gate 3 — providers/orchestration
- Unit tests адаптеров через MockWebServer или эквивалентный локальный HTTP mock.
- Проверить статусы 401, 403, 429, 5xx, timeout, DNS/network failure и некорректный JSON.
- Проверить retry и circuit breaker.
- Проверить параллельные ответы, частичные результаты и отмену.

### Gate 4 — streaming/UI
- Проверить последовательную выдачу токенов.
- Проверить остановку из UI и закрытие сетевого вызова.
- Проверить поведение при обрыве потока и повторном подключении (если поддерживается).
- Проверить сохранение частичного ответа.

### Gate 5 — local runtime
- Зафиксировать модель, формат, размер, лицензию, runtime и требования к RAM/CPU.
- Проверить загрузку, валидацию контрольной суммы и нехватку памяти.
- Отключить сеть и подтвердить локальную генерацию.
- Измерить скорость, задержку первого токена и пиковую память.

### Gate 6 — APK release
- assembleDebug, assembleRelease, lint, unit tests, androidTest.
- Проверить APK signature и SHA-256.
- Установить APK на Android 15+.
- Проверить обновление поверх предыдущей установки только при совпадающем signing key.
- Сохранить APK и отчёты CI как artifacts.

## Правило отчётности

Для каждой контрольной точки фиксировать commit SHA, CI run URL, результат каждого теста, известные ограничения и SHA-256 APK. Не заявлять о физическом устройстве, авиарежиме, сетевых провайдерах или release-подписи, если эти проверки фактически не выполнялись.
