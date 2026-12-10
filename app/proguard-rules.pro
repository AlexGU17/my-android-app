# Правила ProGuard/R8 уточняются по мере подключения конкретных провайдеров и runtime
# локальных embedding-моделей (ТЗ §36 — поставка известных ограничений).

# ONNX Runtime reflection/native bindings (required for R8 release builds).
-keep class ai.onnxruntime.** { *; }
