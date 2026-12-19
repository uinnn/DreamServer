"""Fast test loop: compiles only the files changed since the last full build and gives the command that runs the server with them.

    python tools/dev.py            compile, print what was compiled
    from dev import command        list to start the server: command("-Xmx2G")

The last full build (./gradlew createBundlerJar) must exist, and run/libraries must be filled (start run/ once). Finish with a
full build: it also checks the files that use what you changed.
"""
import os, re, shutil, subprocess, zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
BASE = ROOT / "paper-server/build/libs/paper-server-26.3.local-SNAPSHOT.jar"
OUT = ROOT / "paper-server/build/dev-classes"
SOURCES = [ROOT / "paper-api/src/main/java", ROOT / "paper-server/src/main/java", ROOT / "paper-server/src/minecraft/java"]


def java(tool):
    home = os.environ.get("JAVA_HOME")
    return str(Path(home) / "bin" / tool) if home else tool


def classpath():
    """Exactly the libraries of the server; run/libraries also has those of plugins, in other versions."""
    with zipfile.ZipFile(ROOT / "paper-server/build/libs/paper-bundler-26.3.local-SNAPSHOT.jar") as bundle:
        names = [line.split("\t")[2] for line in bundle.read("META-INF/libraries.list").decode().splitlines() if line]
    api = ROOT / "paper-api/build/libs/paper-api-26.3.local-SNAPSHOT.jar"  # run/ may still have the one before
    return [str(api if "paper-api" in name else ROOT / "run/libraries" / name) for name in names]


def annotations():
    """Only needed to compile, so not among the libraries of the server."""
    found = [p for p in (Path.home() / ".gradle/caches/modules-2/files-2.1/org.jetbrains/annotations").rglob("annotations-*.jar") if "sources" not in p.name]
    return [str(p) for p in sorted(found, key=lambda p: [int(n) for n in re.findall(r"\d+", p.stem)])[-1:]]


def compile_changed():
    since = BASE.stat().st_mtime
    changed = [str(p) for s in SOURCES for p in s.rglob("*.java") if p.stat().st_mtime > since]
    shutil.rmtree(OUT, ignore_errors=True)
    OUT.mkdir(parents=True)
    resources = ROOT / "paper-server/src/main/resources"
    for source, target in [(p, OUT / p.relative_to(resources)) for p in resources.glob("*.txt")] + [(p, OUT / "profiler-web" / p.name) for p in (ROOT / "profiler-web").glob("*.*")]:
        target.parent.mkdir(exist_ok=True)
        shutil.copy(source, target)
    if changed:
        args = OUT.parent / "dev-args.txt"
        quote = lambda s: '"' + s.replace("\\", "/") + '"'
        lines = ["-proc:none", "-nowarn", "-parameters", "-encoding", "UTF-8", "-implicit:none", "-d", quote(str(OUT)), "-cp", quote(os.pathsep.join([str(BASE), *classpath(), *annotations()])), *map(quote, changed)]
        args.write_text("\n".join(lines), encoding="utf-8")
        if subprocess.run([java("javac"), "@" + str(args)]).returncode:
            raise SystemExit("does not compile")
    return changed


def command(*jvm):
    """An argument file: the class path is too long for a Windows command line."""
    args = OUT.parent / "dev-run.txt"
    args.write_text('-cp "' + os.pathsep.join([str(OUT), str(BASE), *classpath()]).replace("\\", "/") + '"', encoding="utf-8")
    return [java("java"), *jvm, "-Dstdout.encoding=UTF-8", "@" + str(args), "org.bukkit.craftbukkit.Main", "--nogui"]


if __name__ == "__main__":
    print(*(Path(c).name for c in compile_changed()), sep="\n")
