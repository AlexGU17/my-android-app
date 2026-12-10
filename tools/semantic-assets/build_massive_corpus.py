#!/usr/bin/env python3
"""Download MASSIVE ru-RU, preserve official splits, and create a reviewed corpus CSV.

The mapping file is intentionally empty until a human approves intent mappings.
Unmapped rows are reported, never guessed or silently relabeled.
"""
from __future__ import annotations

import argparse
import csv
import json
import re
import unicodedata
from collections import Counter, defaultdict
from pathlib import Path

from datasets import load_dataset

ALLOWED = {
    "TECHNICAL", "PROGRAMMING", "SCIENCE", "LEGAL",
    "FINANCE", "GENERAL", "CREATIVE", "ANALYTICAL",
}
SPLITS = {"train": "TRAIN", "validation": "VALIDATION", "test": "TEST"}


def normalize(text: str) -> str:
    value = unicodedata.normalize("NFKC", text).casefold()
    return re.sub(r"\s+", " ", value).strip()


def label_name(dataset, row, field: str) -> str:
    value = row[field]
    feature = dataset.features.get(field)
    if hasattr(feature, "int2str") and isinstance(value, int):
        return str(feature.int2str(value))
    return str(value)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--mapping", type=Path, default=Path("tools/semantic-assets/massive-category-map.json"))
    parser.add_argument("--curated", type=Path, default=Path("tools/semantic-assets/h-orchestra-curated.csv"))
    parser.add_argument("--output", type=Path, default=Path("build/semantic-corpus"))
    args = parser.parse_args()

    mapping_doc = json.loads(args.mapping.read_text(encoding="utf-8"))
    mapping = mapping_doc.get("intents", {})
    invalid = {k: v for k, v in mapping.items() if v not in ALLOWED}
    if invalid:
        raise SystemExit(f"Invalid Category mapping values: {invalid}")

    dataset = load_dataset("AmazonScience/massive", "ru-RU", trust_remote_code=True)
    rows = []
    raw_labels = Counter()
    for upstream_split, split_name in SPLITS.items():
        if upstream_split not in dataset:
            raise SystemExit(f"MASSIVE split missing: {upstream_split}")
        part = dataset[upstream_split]
        for index, row in enumerate(part):
            if "utt" not in row or "intent" not in row:
                raise SystemExit("Unexpected MASSIVE schema: expected utt and intent fields")
            text = str(row["utt"]).strip()
            intent = label_name(part, row, "intent")
            raw_labels[intent] += 1
            rows.append({
                "sample_id": f"massive-ru-{split_name.lower()}-{index:06d}",
                "text": text,
                "normalized": normalize(text),
                "source_label": intent,
                "category": mapping.get(intent, ""),
                "split": split_name,
                "source": "MASSIVE:ru-RU",
                "group_id": f"massive-ru-{split_name.lower()}-{index:06d}",
                "review_status": "approved",
            })

    split_by_text = defaultdict(set)
    for row in rows:
        split_by_text[row["normalized"]].add(row["split"])
    leakage = {text for text, splits in split_by_text.items() if text and len(splits) > 1}
    duplicate_counts = Counter()
    filtered = []
    seen = set()
    for row in rows:
        key = (row["split"], row["normalized"])
        if not row["normalized"] or row["normalized"] in leakage or key in seen:
            continue
        seen.add(key)
        duplicate_counts[row["split"]] += 1
        filtered.append(row)

    args.output.mkdir(parents=True, exist_ok=True)
    raw_path = args.output / "massive-ru-raw-labels.json"
    raw_path.write_text(json.dumps({
        "dataset": "AmazonScience/massive",
        "config": "ru-RU",
        "labelCounts": dict(sorted(raw_labels.items())),
        "crossSplitDuplicateTextsExcluded": len(leakage),
        "mappingVersion": mapping_doc.get("mappingVersion"),
    }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    mapped = [r for r in filtered if r["category"]]
    fields = ["sample_id", "text", "category", "split", "source", "source_label", "group_id", "review_status"]
    massive_path = args.output / "massive-ru-mapped.csv"
    with massive_path.open("w", encoding="utf-8-sig", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=fields)
        writer.writeheader()
        writer.writerows({k: r[k] for k in fields} for r in mapped)

    curated_rows = []
    pending_curated_rows = 0
    if args.curated.exists():
        with args.curated.open(encoding="utf-8-sig", newline="") as stream:
            for row in csv.DictReader(stream):
                if not row.get("text", "").strip():
                    continue
                category = row.get("category", "").strip()
                split = row.get("split", "").strip().upper()
                review_status = row.get("review_status", "").strip().lower()
                if review_status == "pending":
                    pending_curated_rows += 1
                    continue
                if review_status != "approved":
                    raise SystemExit(f"Curated row must have review_status=approved or pending: {row}")
                if category not in ALLOWED or split not in set(SPLITS.values()):
                    raise SystemExit(f"Invalid curated row: {row}")
                curated_rows.append({
                    "sample_id": row["sample_id"].strip(),
                    "text": row["text"].strip(),
                    "category": category,
                    "split": split,
                    "source": "H-ORCHESTRA-CURATED",
                    "source_label": row.get("source_label", "manual"),
                    "group_id": row.get("group_id", row["sample_id"]).strip(),
                    "review_status": "approved",
                })

    combined = mapped + curated_rows
    ids = [r["sample_id"] for r in combined]
    if len(ids) != len(set(ids)):
        raise SystemExit("Duplicate sample_id across MASSIVE and curated corpus")
    norm_splits = defaultdict(set)
    group_splits = defaultdict(set)
    for row in combined:
        norm_splits[normalize(row["text"])].add(row["split"])
        group_splits[row["group_id"]].add(row["split"])
    leakage_after_merge = [t for t, splits in norm_splits.items() if t and len(splits) > 1]
    group_leakage = [group for group, splits in group_splits.items() if len(splits) > 1]
    if leakage_after_merge or group_leakage:
        raise SystemExit(
            f"Cross-split leakage after merge: {len(leakage_after_merge)} duplicate texts, "
            f"{len(group_leakage)} shared groups"
        )

    combined_path = args.output / "h-orchestra-labeled-corpus.csv"
    with combined_path.open("w", encoding="utf-8-sig", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=fields)
        writer.writeheader()
        writer.writerows({k: r[k] for k in fields} for r in combined)

    report = {
        "dataset": "AmazonScience/massive",
        "config": "ru-RU",
        "mappingStatus": mapping_doc.get("status", "UNKNOWN"),
        "rawRows": len(rows),
        "rowsAfterDeduplication": len(filtered),
        "crossSplitDuplicatesExcluded": len(leakage),
        "mappedMassiveRows": len(mapped),
        "curatedRows": len(curated_rows),
        "pendingCuratedRows": pending_curated_rows,
        "combinedRows": len(combined),
        "splitCounts": dict(Counter(r["split"] for r in combined)),
        "unmappedIntents": sorted(set(raw_labels) - set(mapping)),
        "readyForCalibration": bool(mapping) and all(
            any(r["split"] == split and r["category"] == category for r in combined)
            for split in SPLITS.values() for category in ALLOWED
        ),
    }
    (args.output / "dataset-report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
