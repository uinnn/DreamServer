# DreamServer benchmark

Reproducible load test used to accept or reject performance patches.
No patch is "faster" without a before/after result from here.

## What it does
1. Starts the server jar in `benchmark/work/` (wiped each run) with a fixed seed and `online-mode=false`.
2. Forceloads a square around spawn and summons a fixed set of persistent mobs (`--entities`).
3. Waits `--warmup` seconds, then samples `/mspt` every 5 s for `--duration` seconds.
4. Reads GC pauses and heap-after-GC from the JVM unified GC log (`-Xlog:gc`).
5. Writes `benchmark/results/<time>-<label>.json`.

For a fast parallel A/B use `ab.py` (see its docstring).

The EULA is copied from `run/eula.txt`; accept it there first.

## Usage
```sh
# build the jar first
./gradlew createPaperclipJar

python benchmark/benchmark.py --jar "paper-server/build/libs/paper-paperclip-*.jar" --label before
# ...apply a patch, rebuild...
python benchmark/benchmark.py --jar "paper-server/build/libs/paper-paperclip-*.jar" --label after
python benchmark/compare.py benchmark/results/<before>.json benchmark/results/<after>.json
```

Useful options: `--entities 2000`, `--radius 128`, `--warmup 60`, `--duration 120`,
`--memory 2G`, `--jvm-args "-XX:+UseZGC"`.

## Rules for a fair comparison
- Same machine, nothing else heavy running, same parameters (compare.py warns if they differ).
- Run each side at least twice; treat changes under ~3% as noise.
- For live profiling of a running server use the bundled spark: `/spark profiler`.
- **Alternate the order** for sequential runs (A, B, B, A): on this machine the second of two back-to-back runs is
  consistently ~10% slower (thermal/boost), which once made `prison` look slower than `survival` when it was not.

## Network benchmark

`netbench.py` logs in fake players (`NetBots.java`), who walk in circles in one place among mobs, and reports CPU time and
allocation of the network and server threads, packets, socket reads and how fast the network thread answers a ping.

```
python benchmark/netbench.py --bots 60 --label now
python benchmark/netbench.py --bots 60 --ab network.send-together=true --label together   # off, on, on, off in one server
python benchmark/netbench.py --bots 60 --still --mobs 0 --talk 20 --ab network.compress-once=true --label chat
python benchmark/netbench.py --bots 100 --jfr net.jfr                                     # with a flight recording
```

- It runs the last full build plus the changed files (see `tools/dev.py`), with a throwaway world.
- One at a time: two at once disturb each other by more than 50%. Compare the samples, not only the average.
- The bots never compress or encrypt and do not decode most packets; check real clients by hand.
