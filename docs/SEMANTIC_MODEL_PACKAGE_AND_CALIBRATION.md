# Локальная ONNX-модель эмбеддингов и семантическая калибровка

## 1. Статус и безопасный режим

В приложении подключён ONNX Runtime Android и локальный `EmbeddingProvider`. Runtime выполняет инференс на устройстве, без передачи текста в облако. Если модель не импортирована, не прошла проверку или не загрузилась, `LocalEmbeddingProvider` возвращает статус ошибки, а Orchestrator продолжает лексическую маршрутизацию.

Наличие ONNX-модели само по себе НЕ включает SemanticRouter в HYBRID. `HybridRouter` использует семантический вклад только при наличии совместимых эталонов и калибровки, связанной с точными `embeddingModelId`, `modelVersion` и `prototypeSetVersion`.

## 2. Формат пакета модели

Пользователь выбирает каталог через системный SAF picker. В каталоге должны находиться:

- `manifest.json` — идентификатор и версия модели, размерность, лимит токенов, SHA-256 ONNX-файла, минимальный Android API и лицензия;
- `model.onnx` — encoder ONNX;
- `vocab.txt` — WordPiece vocabulary с `[PAD]`, `[UNK]`, `[CLS]`, `[SEP]`.

Пример `manifest.json`:

```json
{
  "embeddingModelId": "cointegrated/rubert-tiny2",
  "modelVersion": "1.0.0",
  "dimensions": 312,
  "maxInputTokens": 256,
  "sha256": "<64 hex chars: SHA-256 of model.onnx>",
  "minApiLevel": 35,
  "license": "MIT",
  "preparedAt": "2026-12-10T00:00:00Z"
}
```

ONNX input signature: `input_ids` (int64), `attention_mask` (int64), optional `token_type_ids` (int64). For RuBERT-tiny2 the exported graph returns CLS pooling as `[1, 312]` directly. Output dimension must equal `dimensions`. The upstream tokenizer is cased (`do_lower_case=false`), so the Android tokenizer must preserve case; the runtime was corrected accordingly.

Текущая реализация токенизатора — базовый WordPiece по `vocab.txt`. Модель с SentencePiece, BPE, byte-level tokenizer, special prefix/suffix conventions, position inputs, multiple outputs or nonstandard pooling is not compatible without a dedicated tokenizer/adapter. Such package must be rejected rather than silently produce invalid vectors.

## 3. Импорт и активация

1. SAF выбирает каталог пакета.
2. Приложение копирует только три ожидаемых файла во внутренний каталог приложения.
3. `DefaultLocalModelLoader` проверяет manifest, API, лицензию, SHA-256 и наличие tokenizer vocabulary.
4. `OnnxRuntimeFactory` создаёт ONNX session и проверяет входы/выходы.
5. Runtime выполняет warm-up.
6. Только после успешной инициализации `LocalEmbeddingProvider` переключается на новый runtime.
7. Путь активного пакета сохраняется в SharedPreferences; при следующем запуске приложения модель повторно валидируется и загружается.

При ошибке предыдущая активная модель остаётся в памяти. Внутренние копии не удаляются автоматически, чтобы не потерять предыдущую версию; очистка неактивных пакетов — отдельная задача.

## 4. Формат набора прототипов

Путь: `filesDir/semantic-artifacts/prototypes.json`. Файл формируется `SemanticArtifactPipeline` только из TRAIN-выборки. В наборе должны присутствовать все категории, кроме `UNKNOWN`.

```json
{
  "schemaVersion": 1,
  "embeddingModelId": "ru-sentence-encoder",
  "modelVersion": "1.0.0",
  "prototypeSetVersion": "ru-corpus-2026-01",
  "prototypes": [
    { "categoryId": "PROGRAMMING", "prototypeId": "train-001", "text": "...", "vector": [0.01, 0.02] }
  ]
}
```

Все векторы должны быть конечными, ненулевыми, иметь одинаковую размерность и относиться к одной версии модели. Репозиторий отклоняет неполный набор категорий или несовпадающую идентичность модели.

## 5. Калибровочный конвейер

`SemanticArtifactPipeline` принимает размеченные примеры `sampleId`, `text`, `category`, `split` (TRAIN/VALIDATION/TEST):

1. Получает эмбеддинги каждого примера одной активной моделью.
2. Строит прототипы только по TRAIN.
3. Рассчитывает max-cosine score каждого примера для каждой категории.
4. Создаёт бинарные наблюдения correct/incorrect, сохраняя исходный `sampleId` как `groupId`, чтобы связанные строки не пересекали выборки.
5. `PlattCalibrationTrainer` обучает параметры Platt только на VALIDATION; TRAIN используется только для построения прототипов.
6. Метрики VALIDATION показывают качество на выборке, использованной для подгонки калибратора; независимый TEST используется только для итоговой оценки и не участвует в подборе параметров.
7. Сохраняет `calibration.json` с идентификаторами модели/набора прототипов, параметрами Platt и метриками Brier, ECE и accuracy@0.5.

В каждой выборке должны присутствовать положительные и отрицательные примеры. Групповая утечка и дублирующиеся sampleId приводят к отказу.

## 6. Формат калибровки

Путь: `filesDir/semantic-artifacts/calibration.json`. Пример:

```json
{
  "schemaVersion": 1,
  "embeddingModelId": "ru-sentence-encoder",
  "modelVersion": "1.0.0",
  "prototypeSetVersion": "ru-corpus-2026-01",
  "calibrationVersion": "platt-1",
  "slope": 2.1,
  "intercept": -0.3,
  "validationMetrics": { "sampleCount": 100, "brierScore": 0.12, "ece": 0.04, "accuracyAtHalf": 0.9 },
  "independentTestMetrics": { "sampleCount": 100, "brierScore": 0.13, "ece": 0.05, "accuracyAtHalf": 0.88 }
}
```

Числа выше — только пример структуры, не фактические результаты H-Orchestra. До формирования настоящего корпуса и проведения независимой оценки файлы калибровки не создаются и семантический вклад остаётся выключенным.

## 7. Ограничения текущей реализации

- ONNX Java inference синхронный; coroutine cancellation проверяется до/после native run, но прервать уже выполняющийся native вызов через Java API нельзя.
- Сейчас поддерживается ограниченный encoder signature и WordPiece. Поддержка конкретной модели должна быть подтверждена smoke-тестом именно на её ONNX-файле.
- Ускорение NNAPI не включено по умолчанию. Сначала нужен корректный CPU baseline; производительность NNAPI зависит от устройства и операторов модели.
- Прототипы и calibration artifacts сейчас читаются из внутреннего каталога приложения. Интерфейс загрузки размеченного корпуса/артефактов и политика подписи/доверия к ним требуют отдельного этапа.
- Нельзя считать точность модели подтверждённой только потому, что калибратор успешно вычислил параметры. Решение о включении требует проверки validation и независимого test по заранее установленным критериям.

## 8. Ссылки

- ONNX Runtime Android installation: https://onnxruntime.ai/docs/install/
- ONNX Runtime mobile deployment guidance: https://onnxruntime.ai/docs/tutorials/mobile/
- ONNX Runtime Java API: https://onnxruntime.ai/docs/get-started/with-java/
- ONNX Runtime Android build and R8 keep rule: https://onnxruntime.ai/docs/build/android.html