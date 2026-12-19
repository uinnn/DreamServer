#!/usr/bin/env python3
"""Compare two benchmark result files: python benchmark/compare.py before.json after.json"""
import json
import sys

METRICS = [
    ("mspt_avg", "lower"), ("mspt_p95_of_5s_avg", "lower"), ("mspt_max", "lower"),
    ("startup_s", "lower"), ("alloc_mb_per_s", "lower"), ("gc_count", "lower"), ("gc_pause_total_ms", "lower"),
    ("gc_pause_max_ms", "lower"), ("heap_after_gc_avg_mb", "lower"), ("heap_after_gc_max_mb", "lower"),
    ("entities_alive", "same"),
]


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    a, b = (json.load(open(p, encoding="utf-8")) for p in sys.argv[1:])
    print(f"{'metric':24} {a['label'][:22]:>22} {b['label'][:22]:>22} {'change':>9}")
    for key, better in METRICS:
        x, y = a.get(key) or 0, b.get(key) or 0
        pct = ((y - x) / x * 100) if x else 0.0
        mark = ""
        if better == "lower" and abs(pct) >= 3:
            mark = "  better" if pct < 0 else "  WORSE"
        print(f"{key:24} {x:>22} {y:>22} {pct:>+8.1f}%{mark}")
    pa = {k: v for k, v in (a.get("params") or {}).items() if k != "jvm_args"}
    pb = {k: v for k, v in (b.get("params") or {}).items() if k != "jvm_args"}
    if pa != pb:
        print("\nwarning: runs used different parameters, comparison is not apples to apples")
    return 0


if __name__ == "__main__":
    sys.exit(main())
