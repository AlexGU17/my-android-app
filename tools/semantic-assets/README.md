# H-Orchestra semantic assets

This directory contains reproducible preparation tools. Model binaries and downloaded
corpora are generated locally and are intentionally not committed to Git.

## Stage 1–2: RuBERT-tiny2 ONNX package

The selected first candidate is cointegrated/rubert-tiny2. The export wrapper
returns the CLS token vector directly, so the ONNX output is [batch, 312].
This avoids relying on the Android runtime's sequence mean-pooling path.

Install the pinned major-version dependencies from requirements.txt, then run:

    python -m venv .venv
    . .venv/bin/activate
    python -m pip install -r tools/semantic-assets/requirements.txt
    python tools/semantic-assets/prepare_rubert_tiny2.py --output build/semantic-model

Expected package files include model.onnx, vocab.txt, manifest.json, and
the tokenizer/model configuration files. The script verifies ONNX structure,
CPUExecutionProvider selection, output shape, finite values, and numerical parity
against PyTorch. It fails closed if the hidden size is not 312.

Android compatibility gate: this export is not considered import-ready until
the app's actual WordPiece tokenizer is parity-tested against Hugging Face on a
Russian/English test corpus. The app runtime currently has its own basic tokenizer;
matching vocabulary alone does not prove tokenization parity. Also confirm that
the model's casing/normalization settings match the app implementation.

## Stage 3: MASSIVE Russian

The dataset preparation step must preserve the upstream train, validation,
and test partitions. MASSIVE labels are not interchangeable with H-Orchestra's
actual Category enum: TECHNICAL, PROGRAMMING, SCIENCE, LEGAL, FINANCE, GENERAL,
CREATIVE, ANALYTICAL, UNKNOWN. Intent-to-category mapping must be reviewed and
versioned; unmapped intents must not be guessed.

Do not put generated/synthetic examples into the independent test set. Any
cross-partition duplicate utterances must be excluded from all partitions or
resolved by a documented manual adjudication.

## Stages 4–6

The next tooling layer will import official MASSIVE Russian splits, apply a reviewed
mapping file to the actual Category enum, merge manually reviewed H-Orchestra
examples, detect exact and normalized duplicate leakage across splits, build
TRAIN-only prototypes, fit Platt calibration on VALIDATION only, and report final
metrics on TEST once, without tuning on TEST.

No placeholder metrics or fabricated prototypes are acceptable. Until the Android
tokenizer parity and on-device tests pass, semantic routing stays disabled.
