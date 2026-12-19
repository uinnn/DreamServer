#!/usr/bin/env python3
"""DreamServer reproducible benchmark.

Starts a server jar in a fresh directory with a fixed seed, applies a fixed
entity workload through the console, samples tick times with /mspt and reads
GC pauses / heap usage from the JVM unified GC log. Results are written as JSON
so two builds (e.g. Paper vs DreamServer, or before/after a patch) can be
compared with compare.py.

Usage:
  python benchmark/benchmark.py --jar paper-server/build/libs/paper-paperclip-*.jar
"""
from __future__ import annotations

import argparse
import datetime as dt
import glob
import json
import os
import re
import shutil
import statistics
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent
ANSI = re.compile(r"\x1b\[[0-9;]*m")
# the line after "Server tick times": "◴ avg/min/max, ..." (the glyph may be mangled by the console encoding)
MSPT_LINE = re.compile(r"INFO\]: \S*\s*([\d.]+)/([\d.]+)/([\d.]+), ")
# e.g. "[2.345s][info][gc] GC(3) Pause Young (Normal) (G1 Evacuation Pause) 120M->40M(512M) 4.321ms"
GC_PAUSE = re.compile(r"GC\(\d+\) Pause .*?(\d+)M->(\d+)M\((\d+)M\) ([\d.]+)ms")

SERVER_PROPERTIES = """\
online-mode=false
level-seed=dreamserver-benchmark
difficulty=normal
spawn-protection=0
view-distance=10
simulation-distance=10
server-port={port}
motd=DreamServer benchmark
"""

ENTITY_TYPES = ["cow", "sheep", "pig", "chicken", "zombie", "skeleton", "villager"]


class Server:
    def __init__(self, cmd: list[str], cwd: Path):
        self.proc = subprocess.Popen(
            cmd, cwd=cwd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace", bufsize=1,
        )
        self.lines: list[str] = []
        self.lock = threading.Lock()
        self.log = open(cwd / "console.log", "w", encoding="utf-8")
        threading.Thread(target=self._pump, daemon=True).start()

    def _pump(self) -> None:
        for raw in self.proc.stdout:
            line = ANSI.sub("", raw.rstrip("\n"))
            self.log.write(line + "\n")
            with self.lock:
                self.lines.append(line)

    def send(self, command: str) -> None:
        self.proc.stdin.write(command + "\n")
        self.proc.stdin.flush()

    def wait_for(self, pattern: str, start: int = 0, timeout: float = 600) -> int:
        rx = re.compile(pattern)
        deadline = time.time() + timeout
        while time.time() < deadline:
            with self.lock:
                for i in range(start, len(self.lines)):
                    if rx.search(self.lines[i]):
                        return i
            if self.proc.poll() is not None:
                raise RuntimeError("server exited before '%s' appeared" % pattern)
            time.sleep(0.2)
        raise TimeoutError(pattern)

    def mark(self) -> int:
        with self.lock:
            return len(self.lines)

    def stop(self) -> None:
        if self.proc.poll() is None:
            self.send("stop")
            try:
                self.proc.wait(timeout=120)
            except subprocess.TimeoutExpired:
                self.proc.kill()
        self.log.close()


def git_commit() -> str:
    try:
        return subprocess.check_output(["git", "rev-parse", "--short", "HEAD"], cwd=ROOT, text=True).strip()
    except Exception:
        return "unknown"


def spawn_workload(server: Server, entities: int, radius: int) -> None:
    server.send(f"forceload add -{radius} -{radius} {radius - 1} {radius - 1}")
    server.send("gamerule spawn_mobs false")
    server.send("gamerule advance_time false")
    server.send("time set 6000")
    side = max(1, int(entities ** 0.5))
    step = max(1, (2 * radius - 8) // side)
    for i in range(entities):
        x = -radius + 4 + (i % side) * step
        z = -radius + 4 + (i // side % side) * step
        kind = ENTITY_TYPES[i % len(ENTITY_TYPES)]
        server.send(f"summon minecraft:{kind} {x} 200 {z} {{PersistenceRequired:1b}}")


GC_UPTIME = re.compile(r"^\[([\d.]+)s\]")


def build_hoppers(server: Server, chains: int) -> None:
    """chains x (chest -> 16 hoppers -> chest), all moving items every tick."""
    for i in range(chains):
        x, z = -100 + (i % 20) * 10, -100 + (i // 20) * 4
        y = 120
        server.send(f"setblock {x} {y} {z} minecraft:chest")
        for slot in range(27):
            server.send(f"item replace block {x} {y} {z} container.{slot} with minecraft:cobblestone 64")
        server.send(f"fill {x + 1} {y} {z} {x + 16} {y} {z} minecraft:hopper[facing=east]")
        server.send(f"setblock {x + 17} {y} {z} minecraft:chest")
        # idle hoppers under the chain (the common case on real servers)
        server.send(f"fill {x} {y - 1} {z} {x + 17} {y - 1} {z} minecraft:hopper[facing=down]")


def build_redstone(server: Server, clocks: int) -> None:
    """clocks x (observer clock driving a 15-block redstone line and lamps)."""
    for i in range(clocks):
        x, z = -100 + (i % 20) * 10, 40 + (i // 20) * 4
        y = 120
        server.send(f"fill {x - 1} {y - 1} {z} {x + 16} {y - 1} {z} minecraft:stone")
        server.send(f"fill {x + 1} {y} {z} {x + 15} {y} {z} minecraft:redstone_wire")
        server.send(f"fill {x + 1} {y} {z + 1} {x + 15} {y} {z + 1} minecraft:redstone_lamp")
        server.send(f"setblock {x} {y} {z} minecraft:observer[facing=up]")
        server.send(f"setblock {x} {y + 1} {z} minecraft:observer[facing=down]")


def parse_gc(path: Path, since_s: float = 0.0) -> dict:
    """GC stats; allocation rate counts only GCs after since_s (JVM uptime) to skip startup."""
    pauses, after = [], []
    allocated_mb, first_t, last_t, prev_after = 0, None, None, None
    if path.exists():
        for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
            m = GC_PAUSE.search(line)
            if m:
                before_mb, after_mb = int(m.group(1)), int(m.group(2))
                after.append(after_mb)
                pauses.append(float(m.group(4)))
                t = GC_UPTIME.search(line)
                t = float(t.group(1)) if t else 0.0
                if t >= since_s:
                    if first_t is None:
                        first_t = t  # window starts at the first GC after since_s
                    else:
                        allocated_mb += max(0, before_mb - prev_after)
                        last_t = t
                prev_after = after_mb
    alloc_rate = round(allocated_mb / (last_t - first_t), 1) if first_t is not None and last_t and last_t > first_t else 0
    return {
        "alloc_mb_per_s": alloc_rate,
        "gc_count": len(pauses),
        "gc_pause_total_ms": round(sum(pauses), 2),
        "gc_pause_avg_ms": round(statistics.mean(pauses), 3) if pauses else 0,
        "gc_pause_max_ms": round(max(pauses), 3) if pauses else 0,
        "heap_after_gc_avg_mb": round(statistics.mean(after), 1) if after else 0,
        "heap_after_gc_max_mb": max(after) if after else 0,
    }


def percentile(values: list[float], p: float) -> float:
    s = sorted(values)
    return s[min(len(s) - 1, int(round(p / 100 * (len(s) - 1))))]


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--jar", required=True, help="server jar (glob allowed)")
    ap.add_argument("--label", default=None, help="name for this run (default: jar name + commit)")
    ap.add_argument("--entities", type=int, default=2000)
    ap.add_argument("--radius", type=int, default=128, help="forceloaded square half-size in blocks")
    ap.add_argument("--warmup", type=int, default=60, help="seconds before sampling")
    ap.add_argument("--duration", type=int, default=120, help="seconds of sampling")
    ap.add_argument("--memory", default="2G", help="-Xms/-Xmx")
    ap.add_argument("--jvm-args", default="", help="extra JVM args (quoted)")
    ap.add_argument("--port", type=int, default=25599)
    ap.add_argument("--workdir", default=str(ROOT / "work"))
    ap.add_argument("--hoppers", type=int, default=0, help="hopper chains to build (scenario)")
    ap.add_argument("--redstone", type=int, default=0, help="observer clocks to build (scenario)")
    ap.add_argument("--world-defaults", default=None, help="file copied to config/paper-world-defaults.yml before start")
    ap.add_argument("--command", action="append", default=[], help="console command run after the scenario is built (repeatable)")
    ap.add_argument("--template", default=None, help="DreamServer template written to dream.yml")
    ap.add_argument("--histogram", action="store_true", help="save a jcmd GC.class_histogram (live objects) at the end")
    ap.add_argument("--keep-world", action="store_true", help="reuse the world from a previous run")
    args = ap.parse_args()

    jars = glob.glob(args.jar)
    if not jars:
        print("jar not found: " + args.jar, file=sys.stderr)
        return 2
    jar = Path(jars[0]).resolve()

    work = Path(args.workdir)
    if work.exists() and not args.keep_world:
        shutil.rmtree(work)
    work.mkdir(parents=True, exist_ok=True)
    eula = work / "eula.txt"
    if not eula.exists():
        accepted = ROOT.parent / "run" / "eula.txt"
        if accepted.exists():
            shutil.copy(accepted, eula)
        else:
            print("Accept the Minecraft EULA first: create run/eula.txt with eula=true", file=sys.stderr)
            return 2
    if args.world_defaults:
        (work / "config").mkdir(exist_ok=True)
        shutil.copy(args.world_defaults, work / "config" / "paper-world-defaults.yml")
    if args.template:
        (work / "dream.yml").write_text(f"template: {args.template}\n", encoding="utf-8")
    (work / "server.properties").write_text(SERVER_PROPERTIES.format(port=args.port), encoding="utf-8")
    gc_log = work / "gc.log"
    if gc_log.exists():
        gc_log.unlink()

    cmd = ["java", f"-Xms{args.memory}", f"-Xmx{args.memory}", f"-Xlog:gc:file={gc_log.name}", "-Dstdout.encoding=UTF-8", "-Dfile.encoding=UTF-8",
           *args.jvm_args.split(), "-jar", str(jar), "--nogui"]
    print("starting:", " ".join(cmd))
    started = time.time()
    server = Server(cmd, work)
    try:
        server.wait_for(r"Done \(")
        startup_s = round(time.time() - started, 2)
        sampling_from = None
        print(f"started in {startup_s}s, spawning {args.entities} entities")
        spawn_workload(server, args.entities, args.radius)
        if args.hoppers:
            build_hoppers(server, args.hoppers)
        if args.redstone:
            build_redstone(server, args.redstone)
        for command in args.command:
            server.send(command)
        print(f"warming up {args.warmup}s")
        time.sleep(args.warmup)

        samples = []
        sampling_from = time.time() - started  # ~JVM uptime when sampling starts
        end = time.time() + args.duration
        while time.time() < end:
            mark = server.mark()
            server.send("mspt")
            idx = server.wait_for(MSPT_LINE.pattern, start=mark, timeout=30)
            m = MSPT_LINE.search(server.lines[idx])
            samples.append([float(m.group(1)), float(m.group(2)), float(m.group(3))])
            time.sleep(5)

        entity_count = None  # best effort: not every console echoes command feedback
        mark = server.mark()
        server.send("execute if entity @e")
        try:
            count_line = server.lines[server.wait_for(r"(?i)count: \d+", start=mark, timeout=10)]
            entity_count = int(re.search(r"(?i)count: (\d+)", count_line).group(1))
        except TimeoutError:
            pass
        histogram = None
        if args.histogram:
            histogram = subprocess.run(["jcmd", str(server.proc.pid), "GC.class_histogram"],
                                       capture_output=True, text=True, errors="replace").stdout
    finally:
        server.stop()

    avgs = [s[0] for s in samples]
    maxs = [s[2] for s in samples]
    result = {
        "label": args.label or f"{jar.stem}@{git_commit()}",
        "time": dt.datetime.now().isoformat(timespec="seconds"),
        "commit": git_commit(),
        "jar": jar.name,
        "params": {k: getattr(args, k) for k in ("entities", "radius", "warmup", "duration", "memory", "jvm_args", "hoppers", "redstone", "command", "template")},
        "startup_s": startup_s,
        "entities_alive": entity_count,
        "mspt_avg": round(statistics.mean(avgs), 3),
        "mspt_p95_of_5s_avg": round(percentile(avgs, 95), 3),
        "mspt_max": round(max(maxs), 3),
        "tps_estimate": round(min(20.0, 1000 / max(50.0, statistics.mean(avgs))), 2),
        **parse_gc(gc_log, sampling_from or 0.0),
        "samples": samples,
    }
    out_dir = ROOT / "results"
    out_dir.mkdir(exist_ok=True)
    stamp = dt.datetime.now().strftime("%Y%m%d-%H%M%S")
    out = out_dir / f"{stamp}-{re.sub(r'[^A-Za-z0-9_.@-]', '_', result['label'])}.json"
    out.write_text(json.dumps(result, indent=2), encoding="utf-8")
    if histogram:
        hist_out = out.with_suffix(".histo.txt")
        hist_out.write_text(histogram, encoding="utf-8")
        print("histogram", hist_out)
        print("\n".join(histogram.splitlines()[:25]))
    print(json.dumps({k: v for k, v in result.items() if k != "samples"}, indent=2))
    print("saved", out)
    return 0


if __name__ == "__main__":
    sys.exit(main())
