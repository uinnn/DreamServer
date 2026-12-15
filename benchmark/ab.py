#!/usr/bin/env python3
"""Run an A/B benchmark of two jars in parallel and print the comparison.

Both servers run at the same time on separate ports and work dirs, so a full
A/B costs one benchmark of wall time instead of four sequential runs.
Parallel runs share the CPU: trust memory metrics (heap, histogram, alloc rate)
fully, and tick-time metrics only for large differences.

  python benchmark/ab.py before.jar after.jar --label structure-cache
  python benchmark/ab.py before.jar after.jar --quick       # ~2.5 min
"""
import argparse
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("before")
    ap.add_argument("after")
    ap.add_argument("--label", default="ab")
    ap.add_argument("--quick", action="store_true", help="short warmup/duration")
    ap.add_argument("--histogram", action="store_true")
    ap.add_argument("--rounds", type=int, default=1)
    ap.add_argument("--before-jvm-args", default="", help="JVM args only for the before side")
    ap.add_argument("--after-jvm-args", default="", help="JVM args only for the after side")
    args, extra = ap.parse_known_args()

    timing = ["--warmup", "30", "--duration", "45"] if args.quick else []
    results = {"before": [], "after": []}
    for r in range(1, args.rounds + 1):
        procs = {}
        for i, side in enumerate(("before", "after")):
            jar = getattr(args, side)
            cmd = [sys.executable, str(ROOT / "benchmark.py"), "--jar", jar,
                   "--label", f"{args.label}-{side}-{r}", "--port", str(25600 + i),
                   "--workdir", str(ROOT / f"work-{side}"), *timing, *extra]
            if args.histogram:
                cmd.append("--histogram")
            side_args = getattr(args, f"{side}_jvm_args")
            if side_args:
                cmd.append(f"--jvm-args={side_args}")
            procs[side] = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
        for side, proc in procs.items():
            out, _ = proc.communicate()
            saved = [l.split("saved ", 1)[1].strip() for l in out.splitlines() if l.startswith("saved ")]
            if proc.returncode != 0 or not saved:
                print(f"[{side}] failed:\n{out[-3000:]}")
                return 1
            results[side].append(saved[0])

    for b, a in zip(results["before"], results["after"]):
        subprocess.run([sys.executable, str(ROOT / "compare.py"), b, a])
        hb, ha = Path(b).with_suffix(".histo.txt"), Path(a).with_suffix(".histo.txt")
        if hb.exists() and ha.exists():
            print("\nheap histogram total (live):")
            for name, h in (("before", hb), ("after", ha)):
                print(f"  {name}: {h.read_text(encoding='utf-8').strip().splitlines()[-1]}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
