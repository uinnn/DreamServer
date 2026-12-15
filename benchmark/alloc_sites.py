#!/usr/bin/env python3
"""Aggregate JFR allocation samples by allocating class and first game-code frames.

  python benchmark/benchmark.py --jar X.jar --label prof "--jvm-args=-XX:StartFlightRecording=filename=rec.jfr,settings=profile,dumponexit=true"
  python benchmark/alloc_sites.py benchmark/work/rec.jfr [--filter AABB] [--top 30] [--depth 3]

Weights are JFR's sampled allocation weight, i.e. an estimate of bytes allocated.
"""
import argparse
import collections
import re
import subprocess
import sys

GAME = ("net.minecraft", "ca.spottedleaf", "io.papermc", "org.bukkit", "com.destroystokyo")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("jfr")
    ap.add_argument("--filter", default=None, help="only object types containing this text")
    ap.add_argument("--top", type=int, default=30)
    ap.add_argument("--depth", type=int, default=3, help="game frames per site")
    args = ap.parse_args()

    out = subprocess.run(["jfr", "print", "--events", "jdk.ObjectAllocationSample", "--stack-depth", "20", args.jfr],
                         capture_output=True, text=True, errors="replace").stdout
    sites, total = collections.Counter(), 0
    for event in out.split("jdk.ObjectAllocationSample")[1:]:
        cls = re.search(r"objectClass = ([^\s(]+)", event)
        weight = re.search(r"weight = ([\d.,]+) (bytes|kB|MB|GB)", event)
        if not cls or not weight:
            continue
        w = float(weight.group(1).replace(",", "")) * {"bytes": 1, "kB": 1e3, "MB": 1e6, "GB": 1e9}[weight.group(2)]
        total += w
        if args.filter and args.filter not in cls.group(1):
            continue
        frames = re.findall(r"\n\s+([\w.$<>]+)\([^)]*\)\s+line: (\d+)", event)
        game = [f"{f.rsplit('.', 2)[-2]}.{f.rsplit('.', 1)[-1]}:{ln}" for f, ln in frames if f.startswith(GAME)][: args.depth]
        sites[(cls.group(1).rsplit(".", 1)[-1], " <- ".join(game) or "?")] += w
    for (cls, site), w in sites.most_common(args.top):
        print(f"{w / total * 100:6.2f}%  {cls:28} {site}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
