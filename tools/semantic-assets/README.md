# H-Orchestra semantic assets

Reproducible preparation tools. Model binaries and downloaded corpora are generated locally and are not committed to Git.

## Stage 1–2: RuBERT-tiny2 ONNX

The candidate is cointegrated/rubert-tiny2. The export wrapper returns the CLS token vector directly, yielding [batch, 312], instead of relying on the Android runtime's sequence mean-pooling path.

    python -m venv .venv
    . .venv/bin/activate
    python -m pip install -r tools/semantic-assets/requirements.txt
    python tools/semantic-assets/prepare_rubert_tiny2.py --output build/semantic-model

The script downloads model/tokenizer/configuration, exports ONNX, checks the ONNX graph, CPUExecutionProvider, shape, finite values, and numerical parity with PyTorch. It fails if hidden size differs from 312.

Important Android gate: matching vocab.txt does not prove tokenizer parity. Before importing this model, compare the app's WordPiece implementation with Hugging Face on a Russian/English test set and confirm casing/normalization. Do not enable semantic routing before this passes.

## Stage 3–4: MASSIVE Russian and H-Orchestra labels

Review massive-category-map.json before mapping. The dataset source is AmazonScience/massive, config ru-RU. Official train/validation/test partitions are preserved. Unmapped intent labels are reported, never guessed.

Fill h-orchestra-curated.csv with unique sample_id, text, exact Category enum value, split (TRAIN/VALIDATION/TEST), source_label, and group_id. Paraphrases or near-duplicates from one source group must stay in one split. Do not use generated examples as independent test evidence.

    python tools/semantic-assets/build_massive_corpus.py --mapping tools/semantic-assets/massive-category-map.json --curated tools/semantic-assets/h-orchestra-curated.csv --output build/semantic-corpus

The script writes label counts, mapped MASSIVE rows, merged corpus, and a report. Normalized utterances duplicated across official splits are excluded. Duplicates reappearing after curated-data merge cause failure.

## Stage 5–6

Build prototypes from TRAIN only, fit Platt calibration on VALIDATION only, and use TEST only for a final independent report. No placeholder metrics or fabricated prototypes are acceptable.
