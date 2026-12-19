"""Network benchmark: fake players gather in one place and the cost of sending to them is measured.

    python benchmark/netbench.py --bots 100 --label before
    python benchmark/netbench.py --bots 100 --set network.send-together=true --label after

Runs the last full build plus the changed files (tools/dev.py). Reports CPU time and allocation of the network threads and of
the server thread, what the players received and how long the network thread takes to answer a ping.
"""
import argparse, json, random, re, shutil, statistics, subprocess, sys, threading, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent
sys.path[:0] = [str(ROOT), str(ROOT.parent / "tools")]
import dev
from benchmark import MSPT_LINE, Server, git_commit

PROPERTIES = """\
online-mode=false
white-list=false
enforce-whitelist=false
level-type=minecraft\\:flat
generate-structures=false
gamemode=creative
max-players=1000
spawn-protection=0
view-distance={view}
simulation-distance=6
server-port={port}
"""
THREAD = re.compile(r'^"([^"]+)".*? cpu=([\d.]+)ms elapsed=[\d.]+s allocated=([\d.]+)([BKMGT]?)', re.M)
UNIT = {"": 1, "B": 1, "K": 1 << 10, "M": 1 << 20, "G": 1 << 30, "T": 1 << 40}


def threads(pid):
    """CPU milliseconds and allocated bytes since the start: [network, server]."""
    text = subprocess.run(["jcmd", str(pid), "Thread.print", "-e"], capture_output=True, text=True, errors="replace").stdout
    total = {"network": [0.0, 0.0], "server": [0.0, 0.0]}
    for name, cpu, size, unit in THREAD.findall(text):
        kind = "network" if name.startswith("Netty") else "server" if name == "Server thread" else None
        if kind:
            total[kind][0] += float(cpu)
            total[kind][1] += float(size) * UNIT[unit]
    return total


def yaml(settings):
    """a.b.c=1 -> nested yaml under overrides:"""
    tree = {"overrides": {}}
    for setting in settings:
        path, value = setting.split("=", 1)
        node = tree["overrides"]
        *parents, last = path.split(".")
        for part in parents:
            node = node.setdefault(part, {})
        node[last] = value
    def lines(node, depth):
        for key, value in node.items():
            if isinstance(value, dict):
                yield "  " * depth + key + ":"
                yield from lines(value, depth + 1)
            else:
                yield "  " * depth + f"{key}: {value}"
    return "\n".join(lines(tree, 0)) + "\n"


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--bots", type=int, default=100)
    ap.add_argument("--mobs", type=int, default=300)
    ap.add_argument("--view", type=int, default=6)
    ap.add_argument("--warmup", type=int, default=15, help="seconds after everybody joined")
    ap.add_argument("--duration", type=int, default=20)
    ap.add_argument("--join-ms", type=int, default=50)
    ap.add_argument("--port", type=int, default=25598)
    ap.add_argument("--set", action="append", default=[], help="dream.yml setting, for example network.chunks.share=true")
    ap.add_argument("--jvm", action="append", default=[], help="JVM argument of the server")
    ap.add_argument("--jfr", help="write a flight recording of the measured time to this file")
    ap.add_argument("--command", action="append", default=[], help="console command before the bots join (repeatable)")
    ap.add_argument("--talk", type=int, default=0, help="messages of about 900 bytes per second to everybody")
    ap.add_argument("--still", action="store_true", help="the bots do not move")
    ap.add_argument("--ab", action="append", default=[], help="setting to turn on and off in the same server, for example network.skip-unchanged=true (repeatable: all together)")
    ap.add_argument("--rounds", type=int, default=1, help="off-on-on-off rounds of --ab")
    ap.add_argument("--no-compile", action="store_true", help="use the classes of the last tools/dev.py")
    ap.add_argument("--label", default="run")
    args = ap.parse_args()

    if not args.no_compile:
        dev.compile_changed()
    work = ROOT / f"work-net-{args.port}"  # another port can run at the same time
    shutil.rmtree(work, ignore_errors=True)
    work.mkdir(parents=True)
    shutil.copy(ROOT.parent / "run/eula.txt", work / "eula.txt")
    (work / "server.properties").write_text(PROPERTIES.format(view=args.view, port=args.port))
    (work / "bukkit.yml").write_text("settings:\n  connection-throttle: -1\n")
    if args.set:
        (work / "dream.yml").write_text(yaml(args.set))
    server = Server(dev.command("-Xms3G", "-Xmx3G", *args.jvm), work)
    bots = None
    try:
        server.wait_for(r"Done \(")
        for command in ("gamerule spawn_mobs false", "gamerule advance_time false", "gamerule respawn_radius 8", "time set 6000", *args.command):
            server.send(command)
        classpath = dev.command()[2]
        bots = subprocess.Popen([dev.java("java"), "-Xmx1G", classpath, str(ROOT / "NetBots.java"), str(args.port), str(args.bots), str(args.view), str(args.join_ms), str(args.still)],
                                stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)

        def ask(command):
            bots.stdin.write(command + "\n")
            bots.stdin.flush()

        def report():
            ask("report")
            while True:
                line = bots.stdout.readline()
                if not line:
                    raise RuntimeError("the bots stopped")
                if line.startswith("{"):
                    return json.loads(line)

        deadline = time.time() + 45 + args.bots * args.join_ms / 1000 * 2
        while report()["playing"] < args.bots:
            if time.time() > deadline or report()["lost"]:
                raise RuntimeError(f"not everybody joined: {report()}")
            time.sleep(1)
        for i in range(args.mobs):
            kind = ("cow", "sheep", "pig", "chicken", "villager")[i % 5]
            server.send(f"execute in minecraft:overworld run summon minecraft:{kind} {i % 20 * 2 - 20} -60 {i // 20 * 2 - 20} {{PersistenceRequired:1b}}")
        if args.talk:
            words = "stone river castle dragon market potion sword forest island bridge tower garden winter silver copper lantern".split()
            def talk():
                while server.proc.poll() is None:
                    text = " ".join(random.choice(words) + str(random.randrange(1000)) for _ in range(90))
                    try:
                        server.send('tellraw @a {"text":"%s","color":"gold"}' % text)
                    except OSError:
                        return
                    time.sleep(1 / args.talk)
            threading.Thread(target=talk, daemon=True).start()
        time.sleep(args.warmup)

        pid = server.proc.pid

        def measure(seconds):
            ask("reset")
            before, start = threads(pid), time.time()
            time.sleep(seconds)
            after, took = threads(pid), time.time() - start
            got = report()
            found = {"lost": got["lost"]}
            for kind in ("network", "server"):
                found[f"{kind}_cpu_ms_per_s"] = (after[kind][0] - before[kind][0]) / took
                found[f"{kind}_alloc_mb_per_s"] = (after[kind][1] - before[kind][1]) / took / (1 << 20)
            found["packets_per_s"] = got["packets"] / took
            found["kb_per_s"] = got["bytes"] / took / 1024
            found["reads_per_s"] = got["reads"] / took
            found["network_us_per_packet"] = found["network_cpu_ms_per_s"] * 1000 / max(1, found["packets_per_s"])
            found["ping_p50_us"], found["ping_p99_us"] = got["ping_p50_us"], got["ping_p99_us"]
            return found, got["types"], took

        result = {"label": args.label, "commit": git_commit(), "bots": args.bots, "mobs": args.mobs, "settings": args.set}
        if args.ab:
            sides = {"off": [], "on": []}
            for side in ("off", "on", "on", "off") * args.rounds:
                for key, value in (setting.split("=", 1) for setting in args.ab):
                    server.send(f"dream template set {key} {value}" if side == "on" else f"dream template unset {key}")
                time.sleep(1.5)
                sides[side].append(measure(args.duration / 2)[0])
            result["ab"] = args.ab
            for name in sides["off"][0]:
                off, on = ([m[name] for m in sides[side]] for side in ("off", "on"))
                a, b = statistics.mean(off), statistics.mean(on)
                result[name] = {"off": round(a, 2), "on": round(b, 2), "change_%": round((b - a) / a * 100, 1) if a else 0, "spread_%": round((max(off) - min(off)) / a * 100, 1) if a else 0, "samples": [[round(v, 1) for v in off], [round(v, 1) for v in on]]}
        else:
            if args.jfr:
                subprocess.run(["jcmd", str(pid), "JFR.start", "name=net", "settings=profile"], capture_output=True)
            found, types, took = measure(args.duration)
            if args.jfr:
                subprocess.run(["jcmd", str(pid), "JFR.stop", "name=net", f"filename={Path(args.jfr).resolve()}"], capture_output=True)
            result |= {k: round(v, 2) for k, v in found.items()}
            result["top_packets"] = {k: [round(n / took), round(b / took / 1024)] for k, (n, b) in sorted(types.items(), key=lambda t: -t[1][0])[:14]}
        mark = server.mark()
        server.send("mspt")
        result["mspt"] = float(MSPT_LINE.search(server.lines[server.wait_for(MSPT_LINE.pattern, start=mark, timeout=30)]).group(1))
    finally:
        if bots:
            bots.kill()
        server.proc.kill()  # the world is thrown away, saving it only takes time
        server.proc.wait()
        server.log.close()

    out = ROOT / "results"
    out.mkdir(exist_ok=True)
    (out / f"net-{time.strftime('%Y%m%d-%H%M%S')}-{re.sub(r'[^A-Za-z0-9_.-]', '_', args.label)}.json").write_text(json.dumps(result, indent=2))
    print(json.dumps(result))


if __name__ == "__main__":
    main()
