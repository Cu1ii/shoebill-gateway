#!/usr/bin/env python3
"""
Extract and redact assistant replies from local Codex CLI session logs (~/.codex/sessions)
into a UTF-8 JSONL corpus for Shoebill Gateway API-key production simulation tests.

Zero third-party dependencies — works on macOS, Linux, and Windows with Python 3.8+.

Usage:
  python3 scripts/extract_codex_corpus.py
  python3 scripts/extract_codex_corpus.py --limit 200 --min-chars 40 --max-chars 2500
  python3 scripts/extract_codex_corpus.py --input ~/.codex/sessions --output local-corpus/codex_replies.jsonl
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import random
import re
import sys
from collections import Counter
from pathlib import Path
from typing import Iterable, List, Optional, Tuple


# Ordered redaction patterns (most specific first)
REDACTION_RULES: List[Tuple[str, re.Pattern[str], str]] = [
    (
        "private_key_block",
        re.compile(
            r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----",
            re.MULTILINE,
        ),
        "[REDACTED_PRIVATE_KEY]",
    ),
    (
        "jwt_token",
        re.compile(r"\beyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\b"),
        "[REDACTED_JWT]",
    ),
    (
        "api_key_prefixed",
        re.compile(
            r"\b(?:sb-sk-[A-Za-z0-9_-]{8,}"
            r"|sk-(?:proj-|ant-|live-|test-)?[A-Za-z0-9_-]{16,}"
            r"|gh[pousr]_[A-Za-z0-9]{20,}"
            r"|github_pat_[A-Za-z0-9_]{20,}"
            r"|AKIA[0-9A-Z]{16}"
            r"|AIza[0-9A-Za-z_-]{35}"
            r"|xox[baprs]-[0-9A-Za-z-]{10,})\b"
        ),
        "[REDACTED_API_KEY]",
    ),
    (
        "bearer_header",
        re.compile(r"(?i)(Bearer\s+)[A-Za-z0-9._~+/=-]{12,}"),
        r"\1[REDACTED_TOKEN]",
    ),
    (
        "secret_assignment",
        re.compile(
            r"(?i)\b((?:api[_-]?key|access[_-]?token|secret[_-]?key|client[_-]?secret|password|passwd|private[_-]?token)"
            r"\s*[:=]\s*['\"]?)([^\s'\"`,;}{]{8,})(['\"]?)"
        ),
        r"\1[REDACTED_SECRET]\3",
    ),
    (
        "email",
        re.compile(r"\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b"),
        "[REDACTED_EMAIL]",
    ),
    (
        "unix_home_path",
        re.compile(r"(?:/Users|/home)/[A-Za-z0-9._-]+(?=/|\b)"),
        "<HOME>",
    ),
    (
        "windows_home_path",
        re.compile(r"[A-Za-z]:\\Users\\[A-Za-z0-9._-]+(?=\\|\b)"),
        r"<HOME>",
    ),
    (
        "ipv4_address",
        re.compile(
            r"\b(?!127\.0\.0\.1\b)(?!0\.0\.0\.0\b)(?!255\.255\.255\.)"
            r"(?:(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\b"
        ),
        "[REDACTED_IP]",
    ),
]


def default_codex_roots(include_archived: bool) -> List[Path]:
    codex_home = Path(os.environ.get("CODEX_HOME", str(Path.home() / ".codex"))).expanduser()
    roots = [codex_home / "sessions"]
    if include_archived:
        roots.append(codex_home / "archived_sessions")
    return roots


def iter_jsonl_files(inputs: List[Path]) -> Iterable[Path]:
    seen = set()
    for root in inputs:
        if not root.exists():
            continue
        if root.is_file():
            resolved = root.resolve()
            if resolved not in seen:
                seen.add(resolved)
                yield root
            continue
        for path in sorted(root.rglob("*.jsonl")):
            resolved = path.resolve()
            if resolved not in seen:
                seen.add(resolved)
                yield path


def extract_text_from_content(content: object) -> str:
    if isinstance(content, str):
        return content.strip()
    if isinstance(content, list):
        parts: List[str] = []
        for item in content:
            if isinstance(item, str):
                if item.strip():
                    parts.append(item.strip())
            elif isinstance(item, dict):
                item_type = str(item.get("type", ""))
                # Keep visible assistant text; skip tool calls or encrypted reasoning blobs
                if item_type in ("", "output_text", "text", "assistant_text"):
                    text = item.get("text")
                    if isinstance(text, str) and text.strip():
                        parts.append(text.strip())
        return "\n".join(parts).strip()
    return ""


def extract_assistant_replies_from_record(obj: dict) -> List[str]:
    """
    Support multiple Codex CLI rollout JSONL schemas:
      1. {"type": "response_item", "payload": {"type": "message", "role": "assistant", "content": [...]}}
      2. {"type": "event_msg", "payload": {"type": "agent_message", "message": "..."}}
      3. {"role": "assistant", "content": ...} or {"type": "message", "role": "assistant", "content": ...}
    """
    replies: List[str] = []
    rec_type = obj.get("type")
    payload = obj.get("payload")

    if rec_type == "response_item" and isinstance(payload, dict):
        if payload.get("type") == "message" and payload.get("role") == "assistant":
            text = extract_text_from_content(payload.get("content"))
            if text:
                replies.append(text)
    elif rec_type == "event_msg" and isinstance(payload, dict):
        if payload.get("type") == "agent_message":
            msg = payload.get("message")
            if isinstance(msg, str) and msg.strip():
                replies.append(msg.strip())
    elif obj.get("role") == "assistant":
        text = extract_text_from_content(obj.get("content"))
        if text:
            replies.append(text)

    return replies


def redact_text(text: str, stats: Counter) -> str:
    result = text
    for name, pattern, replacement in REDACTION_RULES:
        result, count = pattern.subn(replacement, result)
        if count > 0:
            stats[name] += count
    return result


def classify_bucket(char_len: int) -> str:
    if char_len < 200:
        return "short"
    if char_len <= 1000:
        return "medium"
    return "long"


def stratified_sample(items: List[str], limit: int, seed: int) -> List[str]:
    if limit <= 0 or len(items) <= limit:
        return items
    rng = random.Random(seed)
    buckets = {"short": [], "medium": [], "long": []}
    for text in items:
        buckets[classify_bucket(len(text))].append(text)
    for b in buckets.values():
        rng.shuffle(b)

    # Preserve natural proportions while ensuring non-empty buckets are represented
    total = len(items)
    selected: List[str] = []
    quotas = {}
    remaining = limit
    non_empty = [k for k, v in buckets.items() if v]
    for k in non_empty:
        q = max(1, round(limit * (len(buckets[k]) / total)))
        q = min(q, len(buckets[k]))
        quotas[k] = q
    while sum(quotas.values()) > limit:
        largest = max(quotas, key=lambda k: quotas[k])
        quotas[largest] -= 1
    while sum(quotas.values()) < limit:
        candidates = [k for k in non_empty if quotas[k] < len(buckets[k])]
        if not candidates:
            break
        pick = max(candidates, key=lambda k: len(buckets[k]) - quotas[k])
        quotas[pick] += 1

    for k in ("short", "medium", "long"):
        selected.extend(buckets[k][: quotas.get(k, 0)])
    rng.shuffle(selected)
    return selected[:limit]


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Extract & redact local Codex assistant replies for Shoebill Gateway simulation tests."
    )
    parser.add_argument(
        "--input",
        action="append",
        help="Input Codex session directory or .jsonl file (repeatable). Defaults to ~/.codex/sessions.",
    )
    parser.add_argument(
        "--include-archived",
        action="store_true",
        help="Also scan ~/.codex/archived_sessions when using default input.",
    )
    parser.add_argument(
        "--output",
        default="local-corpus/codex_replies.jsonl",
        help="Output JSONL path (default: local-corpus/codex_replies.jsonl, git-ignored).",
    )
    parser.add_argument(
        "--min-chars",
        type=int,
        default=30,
        help="Drop replies shorter than this many characters (default: 30).",
    )
    parser.add_argument(
        "--max-chars",
        type=int,
        default=3000,
        help="Maximum character length per reply (default: 3000).",
    )
    parser.add_argument(
        "--drop-over-max",
        action="store_true",
        help="Drop replies longer than --max-chars instead of truncating them cleanly.",
    )
    parser.add_argument(
        "--limit",
        type=int,
        default=500,
        help="Maximum number of replies to export via stratified sampling (0 = export all; default: 500).",
    )
    parser.add_argument(
        "--seed",
        type=int,
        default=20261230,
        help="Random seed for reproducible stratified sampling.",
    )
    parser.add_argument(
        "--no-redact",
        action="store_true",
        help="Disable automatic PII/secret redaction (NOT recommended).",
    )
    return parser.parse_args()


def main() -> int:
    args = parse_args()
    if args.input:
        input_paths = [Path(p).expanduser() for p in args.input]
    else:
        input_paths = default_codex_roots(args.include_archived)

    files = list(iter_jsonl_files(input_paths))
    if not files:
        checked = ", ".join(str(p) for p in input_paths)
        print(f"[ERROR] No .jsonl files found under: {checked}", file=sys.stderr)
        print("Hint: pass --input /path/to/your/.codex/sessions", file=sys.stderr)
        return 1

    raw_count = 0
    too_short = 0
    over_max_dropped = 0
    truncated_count = 0
    duplicate_count = 0
    bad_json_lines = 0
    redaction_stats: Counter = Counter()

    seen_hashes = set()
    cleaned_replies: List[str] = []

    for fpath in files:
        try:
            with fpath.open("r", encoding="utf-8", errors="replace") as fh:
                for line in fh:
                    line = line.strip()
                    if not line or not line.startswith("{"):
                        continue
                    try:
                        obj = json.loads(line)
                    except json.JSONDecodeError:
                        bad_json_lines += 1
                        continue
                    if not isinstance(obj, dict):
                        continue

                    for reply in extract_assistant_replies_from_record(obj):
                        raw_count += 1
                        normalized = reply.replace("\r\n", "\n").strip()
                        if not args.no_redact:
                            normalized = redact_text(normalized, redaction_stats)
                        if len(normalized) < args.min_chars:
                            too_short += 1
                            continue
                        if len(normalized) > args.max_chars:
                            if args.drop_over_max:
                                over_max_dropped += 1
                                continue
                            normalized = normalized[: args.max_chars].rstrip() + "\n...[truncated]"
                            truncated_count += 1

                        digest = hashlib.sha256(normalized.encode("utf-8")).hexdigest()
                        if digest in seen_hashes:
                            duplicate_count += 1
                            continue
                        seen_hashes.add(digest)
                        cleaned_replies.append(normalized)
        except OSError as exc:
            print(f"[WARN] Skipped unreadable file {fpath}: {exc}", file=sys.stderr)

    if not cleaned_replies:
        print(
            f"[ERROR] Scanned {len(files)} file(s), found {raw_count} raw assistant replies, "
            f"but 0 remained after filtering (min_chars={args.min_chars}, max_chars={args.max_chars}).",
            file=sys.stderr,
        )
        return 2

    exported = stratified_sample(cleaned_replies, args.limit, args.seed)
    out_path = Path(args.output).expanduser()
    out_path.parent.mkdir(parents=True, exist_ok=True)

    bucket_counts: Counter = Counter()
    lengths: List[int] = []
    with out_path.open("w", encoding="utf-8", newline="\n") as out:
        for idx, text in enumerate(exported, start=1):
            char_len = len(text)
            bucket = classify_bucket(char_len)
            bucket_counts[bucket] += 1
            lengths.append(char_len)
            record = {
                "id": idx,
                "bucket": bucket,
                "chars": char_len,
                "est_tokens": max(10, char_len // 3),
                "reply": text,
            }
            out.write(json.dumps(record, ensure_ascii=False) + "\n")

    lengths.sort()
    p50 = lengths[len(lengths) // 2]
    abs_out = out_path.resolve()

    print("=== Codex Corpus Extraction Summary ===")
    print(f"Files scanned       : {len(files)}")
    print(f"Raw replies found   : {raw_count}")
    print(f"Duplicates removed  : {duplicate_count}")
    print(f"Too short dropped   : {too_short}")
    if args.drop_over_max:
        print(f"Over-max dropped    : {over_max_dropped}")
    else:
        print(f"Long replies capped : {truncated_count}")
    if bad_json_lines:
        print(f"Malformed JSON lines: {bad_json_lines}")
    print(f"Exported replies    : {len(exported)} (from {len(cleaned_replies)} unique candidates)")
    print(
        f"Buckets             : short={bucket_counts['short']}, "
        f"medium={bucket_counts['medium']}, long={bucket_counts['long']}"
    )
    print(f"Char length         : min={lengths[0]}, p50={p50}, max={lengths[-1]}")
    if args.no_redact:
        print("Redaction           : DISABLED (--no-redact)")
    else:
        total_redactions = sum(redaction_stats.values())
        detail = ", ".join(f"{k}={v}" for k, v in sorted(redaction_stats.items())) or "none"
        print(f"Redactions applied  : {total_redactions} ({detail})")
    print(f"Output file         : {abs_out}")
    print()
    print("Next steps (run inside backend/):")
    print(
        f"  # 1. Fast L1 zero-middleware simulation (e.g. 50 fabricated user keys + 12 provider keys):\n"
        f'  mvn test -Dtest=ApiKeyDualMockSimulationTest -Dshoebill.sim.corpus="{abs_out}" '
        f"-Dshoebill.sim.keyCount=50 -Dshoebill.sim.providerKeyCount=12"
    )
    print(
        f"  # 2. Full L3 dual-instance real MySQL/Redis/RocketMQ simulation:\n"
        f'  mvn test -Dtest=ApiKeyDualPassSimulationE2EIntegrationTest -Dshoebill.it.enabled=true '
        f'-Dshoebill.sim.corpus="{abs_out}" -Dshoebill.sim.keyCount=30 -Dshoebill.sim.providerKeyCount=10'
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
