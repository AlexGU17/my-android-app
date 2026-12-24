#!/usr/bin/env python3
"""Download RuBERT-tiny2, export a CLS-pooled ONNX encoder, and verify CPU inference.

Run:
  python -m pip install -r tools/semantic-assets/requirements.txt
  python tools/semantic-assets/prepare_rubert_tiny2.py --output build/semantic-model

The exported graph returns [batch, 312] directly (CLS token), matching the
current Android runtime's sentence-vector output path. No cloud inference is used.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import shutil
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
import onnx
import onnxruntime as ort
import torch
from huggingface_hub import snapshot_download
from transformers import AutoModel, AutoTokenizer

MODEL_ID = "cointegrated/rubert-tiny2"
MODEL_REVISION = "2ce1adccbe025d151d8ea9e0b7b7dae79237db28"
MODEL_VERSION = "2ce1adc"
EXPECTED_DIMENSIONS = 312
MAX_LENGTH = 256


class ClsEncoder(torch.nn.Module):
    def __init__(self, encoder: torch.nn.Module):
        super().__init__()
        self.encoder = encoder

    def forward(self, input_ids, attention_mask, token_type_ids):
        output = self.encoder(
            input_ids=input_ids,
            attention_mask=attention_mask,
            token_type_ids=token_type_ids,
            return_dict=True,
        )
        return output.last_hidden_state[:, 0, :]


def android_basic_tokens(text: str) -> list[str]:
    """Mirror the Android runtime's Unicode letter/digit + punctuation split."""
    result: list[str] = []
    current: list[str] = []
    for char in text:
        if char.isalpha() or char.isdigit():
            current.append(char)
        else:
            if current:
                result.append("".join(current))
                current.clear()
            if not char.isspace():
                result.append(char)
    if current:
        result.append("".join(current))
    return result


def verify_tokenizer_parity(tokenizer) -> None:
    probes = [
        "Проверка русскоязычных эмбеддингов.",
        "Как написать программу на Kotlin?",
        "Какая разница между интегралом и производной?",
        "HTTP/2 — протокол: version 2.0",
        "Составь SQL-запрос для PostgreSQL 16.",
    ]
    for text in probes:
        android_pieces = []
        for token in android_basic_tokens(text):
            android_pieces.extend(tokenizer.wordpiece_tokenizer.tokenize(token))
        reference_pieces = tokenizer.tokenize(text)
        if android_pieces != reference_pieces:
            raise SystemExit(
                "Android/Hugging Face tokenizer mismatch for "
                + repr(text)
                + f": android={android_pieces}, reference={reference_pieces}"
            )


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--opset", type=int, default=17)
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)

    source = Path(snapshot_download(repo_id=MODEL_ID, revision=MODEL_REVISION))
    tokenizer = AutoTokenizer.from_pretrained(source, use_fast=False)
    model = AutoModel.from_pretrained(source).cpu().eval()
    dimensions = int(model.config.hidden_size)
    if dimensions != EXPECTED_DIMENSIONS:
        raise SystemExit(f"Expected hidden size {EXPECTED_DIMENSIONS}, got {dimensions}")
    if not (source / "vocab.txt").is_file():
        raise SystemExit("This Android package requires a WordPiece vocab.txt.")
    if tokenizer.pad_token_id is None or tokenizer.cls_token_id is None or tokenizer.sep_token_id is None:
        raise SystemExit("Tokenizer is missing required BERT special tokens.")
    if getattr(tokenizer, "do_lower_case", None) is not False:
        raise SystemExit("Android runtime is configured for cased WordPiece; tokenizer do_lower_case must be false.")

    for name in ("vocab.txt", "tokenizer_config.json", "special_tokens_map.json", "config.json"):
        candidate = source / name
        if candidate.exists():
            shutil.copy2(candidate, output / name)
    shutil.copy2(source / "vocab.txt", output / "vocab.txt")

    verify_tokenizer_parity(tokenizer)
    wrapper = ClsEncoder(model).eval()
    sample = tokenizer(
        ["Проверка русскоязычных эмбеддингов.", "Как написать программу на Kotlin?"],
        padding="max_length",
        truncation=True,
        max_length=16,
        return_tensors="pt",
    )
    ids = sample["input_ids"]
    mask = sample["attention_mask"]
    token_types = sample.get("token_type_ids", torch.zeros_like(ids))
    onnx_path = output / "model.onnx"
    torch.onnx.export(
        wrapper,
        (ids, mask, token_types),
        str(onnx_path),
        input_names=["input_ids", "attention_mask", "token_type_ids"],
        output_names=["sentence_embedding"],
        dynamic_axes={
            "input_ids": {0: "batch", 1: "sequence"},
            "attention_mask": {0: "batch", 1: "sequence"},
            "token_type_ids": {0: "batch", 1: "sequence"},
            "sentence_embedding": {0: "batch"},
        },
        opset_version=args.opset,
        do_constant_folding=True,
        dynamo=False,
    )
    onnx.checker.check_model(onnx.load(str(onnx_path)))

    session = ort.InferenceSession(str(onnx_path), providers=["CPUExecutionProvider"])
    if session.get_providers()[0] != "CPUExecutionProvider":
        raise SystemExit(f"CPU provider was not selected: {session.get_providers()}")
    test_texts = [
        "Проверка русскоязычных эмбеддингов.",
        "Как написать программу на Kotlin?",
        "Какая разница между интегралом и производной?",
    ]
    encoded = tokenizer(test_texts, padding=True, truncation=True, max_length=MAX_LENGTH, return_tensors="np")
    feed = {
        "input_ids": encoded["input_ids"].astype(np.int64),
        "attention_mask": encoded["attention_mask"].astype(np.int64),
        "token_type_ids": encoded.get("token_type_ids", np.zeros_like(encoded["input_ids"])).astype(np.int64),
    }
    actual = session.run(["sentence_embedding"], feed)[0]
    if actual.shape != (len(test_texts), EXPECTED_DIMENSIONS):
        raise SystemExit(f"Unexpected output shape: {actual.shape}")
    if not np.isfinite(actual).all():
        raise SystemExit("ONNX output contains NaN or Infinity")
    if np.any(np.linalg.norm(actual, axis=1) < 1e-12):
        raise SystemExit("ONNX produced a zero vector")

    with torch.inference_mode():
        expected = wrapper(
            torch.from_numpy(feed["input_ids"]),
            torch.from_numpy(feed["attention_mask"]),
            torch.from_numpy(feed["token_type_ids"]),
        ).numpy()
    max_abs_error = float(np.max(np.abs(actual - expected)))
    if max_abs_error > 2e-3:
        raise SystemExit(f"ONNX/PyTorch parity failed: max_abs_error={max_abs_error}")

    manifest = {
        "embeddingModelId": MODEL_ID,
        "modelVersion": MODEL_VERSION,
        "sourceRevision": MODEL_REVISION,
        "dimensions": EXPECTED_DIMENSIONS,
        "maxInputTokens": MAX_LENGTH,
        "sha256": sha256(onnx_path),
        "vocabSha256": sha256(output / "vocab.txt"),
        "minApiLevel": 35,
        "license": "MIT",
        "pooling": "CLS",
        "outputName": "sentence_embedding",
        "tokenizer": "WordPiece",
        "preparedAt": datetime.now(timezone.utc).isoformat(),
        "verification": {
            "provider": "CPUExecutionProvider",
            "outputShape": list(actual.shape),
            "maxAbsErrorVsPyTorch": max_abs_error,
            "finite": True,
        },
    }
    (output / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"status": "PASS", "output": str(output), "manifest": manifest}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
