# Stage 1 — Core contracts and stabilization

Baseline: `527cb4ebd7cccbb891ccb7bdf5105b0d8e1e0733`
Working branch: `feature/stage-1-core-stabilization`

This stage preserves the existing Core architecture, existing provider adapters, and native streaming. It does not merge HLM with HODS and does not introduce Active Inference.

## 1. LLM Provider contract

The existing `LLMProvider` remains the only provider adapter contract. `LLMRequest.requestId` identifies one provider/model attempt; optional `operationId` correlates attempts belonging to the same Orchestrator operation. Orchestrator now generates distinct attempt IDs, and ParallelExecutor propagates the operation ID to terminal responses. Orchestrator and ParallelExecutor must depend on `ProviderManager` / `LLMProvider`, never on concrete adapter classes.

Compatibility rules:

- Existing `sendRequest`, `sendRequestStreaming`, `getModels`, and `testConnection` signatures remain available.
- The default `sendRequestStreaming` implementation remains the compatibility fallback for adapters that only support ordinary requests.
- Provider capabilities are opt-in. An adapter that has not explicitly declared a capability is treated as not supporting it.
- API keys, OAuth tokens, Git credentials, and other secrets never belong in `ProviderConfig`, `LLMRequest`, capability metadata, or logs.

## 2. Capability Registry

`CapabilityRegistry` is a read-only facade over the existing `ProviderManager`. It is not a second provider registry and does not own registration, persistence, authentication, or adapter lifecycle.

The initial capability vocabulary is deliberately conservative:

- STREAMING
- REQUEST_CANCELLATION
- STRUCTURED_OUTPUT
- TOOL_CALLING
- VISION

A capability must remain absent until it has an adapter-level contract and a passing test against a deterministic mock endpoint or a supported runtime. Provider-level declarations are provisional where model capabilities differ; the next refinement may add per-model capability metadata without changing Orchestrator.

## 3. Streaming lifecycle — required behavior

The existing stream path is retained: UI → Orchestrator → ParallelExecutor → LLMProvider → provider HTTP stream.

Required lifecycle states for the next implementation slice:

1. CREATED
2. ROUTING
3. CONNECTING
4. STREAMING
5. COMPLETED
6. FAILED
7. CANCELLED
8. TIMED_OUT

Requirements:

- Each operation has one stable operation identifier; each model attempt has its own request identifier.
- Delta callbacks are ordered per model attempt and never delivered after a terminal state.
- A successful stream produces exactly one terminal COMPLETED event.
- HTTP errors, parse errors and provider errors produce FAILED with a safe error code.
- Timeout produces TIMED_OUT and cancels the underlying HTTP call.
- User cancellation propagates as cancellation; it must not be silently converted to an ordinary provider error.
- Parallel requests retain partial completed responses when another request fails or the user cancels the overall operation.
- Non-streaming adapters continue to work through the default fallback.
- Empty/unsupported streaming responses may fall back to ordinary request only when the adapter explicitly allows it; avoid unbounded retries or duplicate user-visible output.

## 4. Orchestrator / ParallelExecutor

- Preserve per-model timeout and bounded parallelism.
- Preserve deterministic result ordering by input request order.
- Preserve early persistence via `onResponseReady`.
- Verify cancellation behavior, including completed responses and cancellation markers for unfinished requests.
- Do not let one provider's failure cancel independent provider requests.
- Validate request identity: the operation identifier is shared across the orchestration; each provider/model attempt has a distinct request identifier.

## 5. ONNX inference and model restore

The code currently contains `OnnxEmbeddingRuntime`, WordPiece tokenization, tensor execution, output-shape checks, `LocalEmbeddingProvider`, `DefaultLocalModelLoader`, `EmbeddingModelManager`, and `EmbeddingModelBootstrapper`.

Current evidence is not sufficient to claim real inference is validated: existing loader tests use a four-byte placeholder named `model.onnx`, which verifies package checksums but is not a valid ONNX model. There is no checked-in model fixture in the repository tree.

Acceptance requires:

- A small, licensed, deterministic ONNX test fixture with known input/output, or a separately supplied approved test model.
- Real ORT session creation and inference on API 35 test environment.
- Output dimension, finite values, normalization and deterministic repeatability checks.
- Cancellation and release tests.
- Restore of the last selected model from app-private storage.
- Corrupt/missing/incompatible model must fail closed and leave the previous active model intact.
- Model load failure must not block chat; semantic routing falls back to lexical routing.

Do not claim this acceptance is met using a fake runtime or a placeholder file.

## 6. Unified provider registry

The persistent `ConfiguredProviderRegistry` remains the single configuration path and delegates active instances to `ProviderManager`.

Current built-in managed types include native OpenAI, OpenAI-compatible endpoints, DeepSeek, Qwen, GigaChat, and YandexGPT. Native OpenAI is now registered as its own managed type; user-defined OpenAI-compatible endpoints remain separate.

Acceptance:

- Add, test, restore, list, and remove each supported adapter through the same registry.
- Verify provider/model identifiers and parameter ranges.
- Verify credentials are stored only through SecurityManager.
- Verify missing credentials and malformed metadata are reported without crashing startup.
- Verify GigaChat OAuth and certificate setup separately from ordinary API-key adapters.
- Verify streaming and fallback behavior per adapter using MockWebServer.
- Do not mark an adapter capability supported until a test proves it.

## 7. Test plan and exit criteria

The existing CI tests and Android Lint remain mandatory. Add focused tests for:

- CapabilityRegistry opt-in and unknown-provider behavior.
- LLMProvider backward-compatible streaming fallback.
- Native SSE deltas, empty-stream fallback, HTTP error, timeout, cancellation.
- Parallel streaming partial results, ordering, per-provider failure isolation and cancellation.
- Orchestrator persistence and lexical fallback when embeddings are unavailable.
- ConfiguredProviderRegistry add/restore/remove and missing credentials for all managed types.
- ONNX runtime with a real test model and model restore lifecycle.

Stage 1 is complete only when the full test suite, Android Lint, debug APK build and APK integrity check pass on the feature branch, and the actual ONNX inference test uses a valid model artifact. A successful build alone is not proof of semantic model quality.
