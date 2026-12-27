#!/usr/bin/env python3
"""統計 Claude Code 對話紀錄（~/.claude/projects/<專案>/*.jsonl，含子代理）的 token 用量，依模型分開。

用法：python3 tools/token_usage.py [--since 2026-12-27T09:00:08Z] [--until ...] [紀錄目錄]
同一則回應會在紀錄裡出現多次（串流分段），以 message.id 去重。
輸出：每個模型的呼叫數、輸入、輸出、快取讀、快取寫，以及「等效輸入」= 輸入 + 快取寫 × 1.25 + 快取讀 × 0.1（粗估成本用）。
"""
import argparse
import collections
import glob
import json
import os


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("dir", nargs="?", default=os.path.expanduser("~/.claude/projects/-home-user-caocao"))
    ap.add_argument("--since")
    ap.add_argument("--until")
    a = ap.parse_args()
    files = glob.glob(os.path.join(a.dir, "**", "*.jsonl"), recursive=True)
    tot = collections.defaultdict(collections.Counter)
    seen = set()
    for f in files:
        sub = os.sep + "subagents" + os.sep in f or f.count(os.sep) > a.dir.count(os.sep) + 1
        for line in open(f, encoding="utf-8", errors="replace"):
            try:
                d = json.loads(line)
            except ValueError:
                continue
            m = d.get("message")
            if not isinstance(m, dict) or not m.get("usage"):
                continue
            ts = d.get("timestamp", "")
            if a.since and ts < a.since or a.until and ts > a.until:
                continue
            key = (m.get("id"), f)
            if m.get("id") in seen:
                continue
            seen.add(m.get("id"))
            u = m["usage"]
            c = tot[(m.get("model"), "子代理" if sub else "主對話")]
            c["呼叫"] += 1
            c["輸入"] += u.get("input_tokens") or 0
            c["輸出"] += u.get("output_tokens") or 0
            c["快取讀"] += u.get("cache_read_input_tokens") or 0
            c["快取寫"] += u.get("cache_creation_input_tokens") or 0
    for (model, where), c in sorted(tot.items(), key=lambda x: str(x[0])):
        if model == "<synthetic>":
            continue
        eq = c["輸入"] + c["快取寫"] * 1.25 + c["快取讀"] * 0.1
        print(f"{model:24s} {where}：呼叫 {c['呼叫']}、輸入 {c['輸入']:,}、輸出 {c['輸出']:,}、"
              f"快取讀 {c['快取讀']:,}、快取寫 {c['快取寫']:,}、等效輸入 {eq:,.0f}")


if __name__ == "__main__":
    main()
