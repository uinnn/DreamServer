#!/usr/bin/env python3
"""DreamServer disk analyzer - where does a Minecraft server's disk space go?

Read-only. Works on any Java Edition server folder (vanilla, Paper, DreamServer), no server needed.

  python tools/disk_analyzer.py /path/to/server                 # overview + every world
  python tools/disk_analyzer.py /path/to/server --samples 5000  # more chunks for the content analysis
  python tools/disk_analyzer.py /path/to/server --json out.json # machine-readable result

Reports:
  1. folder sizes (worlds, dimensions, region/entities/poi, playerdata, logs, plugins, backups...)
  2. region file layout: useful data vs 4 KiB sector padding and unused sectors, compression types, .mcc
  3. chunk content (sampled): weight of every NBT field, virgin chunks (InhabitedTime == 0), air-only sections
  4. estimated savings of each storage technique, measured by recompressing the sampled chunks with zlib
     (zstd needs the 'zstandard' package: pip install zstandard; it is optional)
"""
from __future__ import annotations

import argparse
import gzip
import json
import os
import struct
import sys
import zlib
from collections import Counter, defaultdict
from pathlib import Path

try:
    import zstandard  # optional
except ImportError:
    zstandard = None

SECTOR = 4096

# ----------------------------------------------------------------------------- NBT (read-only, with spans)

END, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BYTE_ARRAY, STRING, LIST, COMPOUND, INT_ARRAY, LONG_ARRAY = range(13)
FIXED = {BYTE: 1, SHORT: 2, INT: 4, LONG: 8, FLOAT: 4, DOUBLE: 8}


class Reader:
    def __init__(self, data: bytes):
        self.d = data
        self.p = 0

    def u8(self):
        v = self.d[self.p]; self.p += 1; return v

    def i32(self):
        v = struct.unpack_from(">i", self.d, self.p)[0]; self.p += 4; return v

    def string(self):
        n = struct.unpack_from(">H", self.d, self.p)[0]; self.p += 2
        s = self.d[self.p:self.p + n].decode("utf-8", "replace"); self.p += n
        return s

    def skip(self, t):
        if t in FIXED:
            self.p += FIXED[t]
        elif t == BYTE_ARRAY:
            n = self.i32(); self.p += n  # read the length first: "self.p += self.i32()" would lose the 4 bytes
        elif t == INT_ARRAY:
            n = self.i32(); self.p += 4 * n
        elif t == LONG_ARRAY:
            n = self.i32(); self.p += 8 * n
        elif t == STRING:
            self.p += 2 + struct.unpack_from(">H", self.d, self.p)[0]
        elif t == LIST:
            et = self.u8(); n = self.i32()
            if et in FIXED:
                self.p += FIXED[et] * max(0, n)
            else:
                for _ in range(n):
                    self.skip(et)
        elif t == COMPOUND:
            while True:
                ct = self.u8()
                if ct == END:
                    return
                self.string()
                self.skip(ct)

    def value(self, t):
        """Decodes small values we care about (numbers, strings, compounds/lists of them)."""
        if t == BYTE:
            v = struct.unpack_from(">b", self.d, self.p)[0]; self.p += 1; return v
        if t == SHORT:
            v = struct.unpack_from(">h", self.d, self.p)[0]; self.p += 2; return v
        if t == INT:
            return self.i32()
        if t == LONG:
            v = struct.unpack_from(">q", self.d, self.p)[0]; self.p += 8; return v
        if t == STRING:
            return self.string()
        if t == COMPOUND:
            out = {}
            while True:
                ct = self.u8()
                if ct == END:
                    return out
                name = self.string()
                if ct in (BYTE, SHORT, INT, LONG, STRING, COMPOUND, LIST):
                    out[name] = self.value(ct)
                else:
                    self.skip(ct)
                    out[name] = None
        if t == LIST:
            et = self.u8(); n = self.i32()
            return [self.value(et) for _ in range(n)] if et in (BYTE, SHORT, INT, LONG, STRING, COMPOUND, LIST) else [self.skip(et) for _ in range(n)]
        self.skip(t)
        return None


def chunk_fields(raw: bytes):
    """Top-level field spans, section field spans and a few values of one chunk NBT."""
    r = Reader(raw)
    if r.u8() != COMPOUND:
        return None
    r.string()
    fields, section_fields, info = {}, Counter(), {}
    while True:
        start = r.p
        t = r.u8()
        if t == END:
            break
        name = r.string()
        if name == "sections" and t == LIST:
            et = r.u8(); n = r.i32()
            info["sections"] = n
            air = 0
            for _ in range(n):
                if et != COMPOUND:
                    r.skip(et); continue
                section_air = None
                while True:
                    s0 = r.p
                    st = r.u8()
                    if st == END:
                        break
                    sname = r.string()
                    if sname == "block_states" and st == COMPOUND:
                        v0 = r.p
                        states = r.value(COMPOUND)
                        palette = states.get("palette") or []
                        if len(palette) == 1 and isinstance(palette[0], dict) and palette[0].get("Name") in ("minecraft:air", "minecraft:cave_air", "minecraft:void_air"):
                            section_air = True
                        r.p = v0
                        r.skip(st)
                    else:
                        r.skip(st)
                    section_fields[sname] += r.p - s0
                if section_air:
                    air += 1
            info["air_sections"] = air
        elif name in ("InhabitedTime", "LastUpdate") and t == LONG:
            info[name] = r.value(t)
        elif name in ("Status", "status") and t == STRING:
            info["Status"] = r.value(t)
        else:
            r.skip(t)
        fields[name] = r.p - start
    return fields, section_fields, info


def strip(raw: bytes, drop_top=(), drop_section=(), drop_air=False) -> bytes:
    """Rewrites the chunk NBT without some fields (byte-level copy, no re-encoding of the rest)."""
    r = Reader(raw)
    out = bytearray()
    t = r.u8(); out.append(t)
    s0 = r.p; r.string(); out += raw[s0:r.p]
    while True:
        start = r.p
        t = r.u8()
        if t == END:
            out.append(END)
            return bytes(out)
        name = r.string()
        if name in drop_top:
            r.skip(t); continue
        if name == "sections" and t == LIST and (drop_section or drop_air):
            header_end = r.p
            et = r.u8(); n = r.i32()
            kept = []
            for _ in range(n):
                sec = bytearray()
                is_air = False
                while True:
                    f0 = r.p
                    ft = r.u8()
                    if ft == END:
                        sec.append(END)
                        break
                    fname = r.string()
                    v0 = r.p
                    if fname == "block_states" and ft == COMPOUND:
                        states = r.value(COMPOUND)
                        pal = states.get("palette") or []
                        is_air = len(pal) == 1 and isinstance(pal[0], dict) and pal[0].get("Name") in ("minecraft:air", "minecraft:cave_air", "minecraft:void_air")
                        r.p = v0
                    r.skip(ft)
                    if fname not in drop_section:
                        sec += raw[f0:r.p]
                if not (drop_air and is_air):
                    kept.append(bytes(sec))
            out += raw[start:header_end] + bytes([et]) + struct.pack(">i", len(kept)) + b"".join(kept)
            continue
        r.skip(t)
        out += raw[start:r.p]


# ----------------------------------------------------------------------------- region files

ZSTD_DICTS = {}


def load_zstd_dictionaries(server: Path):
    """DreamServer zstd chunks need the dictionaries saved next to the server and inside each world."""
    if not zstandard:
        return
    for folder in [server / "zstd-dictionaries"] + list(server.glob("*/dreamserver/zstd-dictionaries")):
        for f in folder.glob("*.dict"):
            data = f.read_bytes()
            ZSTD_DICTS[zstandard.ZstdCompressionDict(data).dict_id()] = data


def decompress_zstd(data: bytes):
    if not zstandard:
        return None
    n = struct.unpack_from(">H", data, 0)[0]
    if data[2:2 + n] != b"dreamserver:zstd":
        return None
    frame = data[2 + n:]
    params = zstandard.get_frame_parameters(frame)
    if params.dict_id:
        raw = ZSTD_DICTS.get(params.dict_id)
        if raw is None:
            return None
        return zstandard.ZstdDecompressor(dict_data=zstandard.ZstdCompressionDict(raw)).decompress(frame)
    return zstandard.ZstdDecompressor().decompress(frame)


def decompress(kind: int, data: bytes):
    try:
        if kind == 127:
            return decompress_zstd(data)
        if kind == 2:
            return zlib.decompress(data)
        if kind == 1:
            return gzip.decompress(data)
        if kind == 3:
            return data
        if kind == 4:
            return None  # lz4 block stream: needs the lz4 package, skipped
    except Exception:
        return None
    return None


def region_files(world: Path, kind: str):
    return sorted(p for p in world.rglob("*") if p.suffix in (".mca", ".dreg") and p.parent.name == kind)


DREG_HEADER = 64 + 1024 * 8


def dreg_entries(data: bytes):
    """(index, payload) of every live chunk in a DreamServer .dreg container."""
    for i in range(1024):
        off, length = struct.unpack_from(">II", data, 64 + i * 8)
        if off and off + length <= len(data) and length > 20:
            yield i, data[off + 20:off + length]


def layout(files):
    out = dict(files=0, bytes=0, chunks=0, payload=0, padding=0, free=0, external=0, compression=Counter())
    for f in files:
        data = f.read_bytes()
        out["files"] += 1
        out["bytes"] += len(data)
        if f.suffix == ".dreg":
            live = 0
            for i, payload in dreg_entries(data):
                off, length = struct.unpack_from(">II", data, 64 + i * 8)
                live += length
                out["chunks"] += 1
                out["compression"][{1: "gzip", 2: "deflate", 3: "none", 4: "lz4", 127: "zstd/custom"}.get(payload[0] & 127, "?") + " (.dreg)"] += 1
            out["payload"] += live
            out["free"] += max(0, len(data) - DREG_HEADER - live)
            continue
        if len(data) < 2 * SECTOR:
            continue
        used = 0
        for i in range(1024):
            off = struct.unpack_from(">I", data, i * 4)[0]
            sector, count = off >> 8, off & 0xFF
            if sector < 2 or count == 0 or sector * SECTOR + 5 > len(data):
                continue
            length = struct.unpack_from(">I", data, sector * SECTOR)[0]
            kind = data[sector * SECTOR + 4]
            payload = min(count * SECTOR, 4 + length)
            out["chunks"] += 1
            out["payload"] += payload
            out["padding"] += count * SECTOR - payload
            used += count * SECTOR
            if kind & 128:
                out["external"] += 1
            out["compression"][{1: "gzip", 2: "deflate", 3: "none", 4: "lz4", 127: "zstd/custom"}.get(kind & 127, f"type {kind & 127}")] += 1
        out["free"] += max(0, len(data) - 2 * SECTOR - used)
    out["compression"] = dict(out["compression"])
    return out


def iter_chunks(files, limit):
    per_file = max(1, -(-limit // max(1, len(files))))
    total = 0
    for f in files:
        if total >= limit:
            return
        data = f.read_bytes()
        if f.suffix == ".dreg":
            for _, payload in dreg_entries(data):
                if total >= limit:
                    return
                raw = decompress(payload[0] & 127, payload[1:])
                if raw:
                    total += 1
                    yield raw
            continue
        if len(data) < 2 * SECTOR:
            continue
        taken = 0
        for i in range(1024):
            if taken >= per_file or total >= limit:
                break
            off = struct.unpack_from(">I", data, i * 4)[0]
            sector = off >> 8
            if sector < 2 or sector * SECTOR + 5 > len(data):
                continue
            length = struct.unpack_from(">I", data, sector * SECTOR)[0]
            kind = data[sector * SECTOR + 4]
            if kind & 128:
                continue
            raw = decompress(kind, data[sector * SECTOR + 5:sector * SECTOR + 4 + length])
            if raw:
                taken += 1
                total += 1
                yield raw


def content(world: Path, limit: int):
    files = region_files(world, "region")
    c = dict(chunks=0, raw=0, virgin=0, virgin_z=0, sections=0, air=0, fields=Counter(), section_fields=Counter(), status=Counter(),
             zlib=0, no_light=0, no_heightmaps=0, no_air=0, all=0, zstd3=0, zstd19=0)
    z3 = zstandard.ZstdCompressor(level=3) if zstandard else None
    z19 = zstandard.ZstdCompressor(level=19) if zstandard else None
    for raw in iter_chunks(files, limit):
        parsed = chunk_fields(raw)
        if not parsed:
            continue
        fields, sfields, info = parsed
        c["chunks"] += 1
        c["raw"] += len(raw)
        c["fields"].update(fields)
        c["section_fields"].update(sfields)
        c["status"][info.get("Status", "?")] += 1
        c["sections"] += info.get("sections", 0)
        c["air"] += info.get("air_sections", 0)
        base = len(zlib.compress(raw, 6))
        c["zlib"] += base
        c["no_light"] += len(zlib.compress(strip(raw, drop_section=("BlockLight", "SkyLight")), 6))
        c["no_heightmaps"] += len(zlib.compress(strip(raw, drop_top=("Heightmaps",)), 6))
        c["no_air"] += len(zlib.compress(strip(raw, drop_air=True), 6))
        c["all"] += len(zlib.compress(strip(raw, drop_top=("Heightmaps",), drop_section=("BlockLight", "SkyLight"), drop_air=True), 6))
        if z3:
            c["zstd3"] += len(z3.compress(raw))
            c["zstd19"] += len(z19.compress(raw))
        if info.get("InhabitedTime", 0) == 0:
            c["virgin"] += 1
            c["virgin_z"] += base
    return c


# ----------------------------------------------------------------------------- folders

def size(path: Path) -> int:
    if path.is_file():
        return path.stat().st_size
    total = 0
    for root, _, files in os.walk(path):
        for name in files:
            try:
                total += os.path.getsize(os.path.join(root, name))
            except OSError:
                pass
    return total


def world_parts(world: Path):
    parts = Counter()
    for root, _, files in os.walk(world):
        rel = Path(root).relative_to(world).parts
        key = "(files)" if not rel else rel[0]
        for i, d in enumerate(rel):
            if d in ("region", "entities", "poi"):
                dim = "/".join(rel[:i])
                dim = "nether" if ("DIM-1" in dim or "the_nether" in dim) else "end" if ("DIM1" in dim or "the_end" in dim) else (rel[i - 1] if i else "")
                key = f"{dim}/{d}" if dim else d
                break
        for name in files:
            try:
                parts[key] += os.path.getsize(os.path.join(root, name))
            except OSError:
                pass
    return parts


# ----------------------------------------------------------------------------- report

def human(n: float) -> str:
    for unit in ("B", "KiB", "MiB", "GiB", "TiB"):
        if n < 1024 or unit == "TiB":
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024


def pct(part, whole):
    return f"{(part / whole * 100) if whole else 0:.1f}%"


def saving(base, variant):
    return f"{(1 - variant / base) * 100:+.1f}%".replace("+", "-", 1) if base else "-"


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("server", type=Path)
    ap.add_argument("--samples", type=int, default=2000, help="chunks analysed per world (content + savings)")
    ap.add_argument("--json", type=Path, help="also write the result as JSON")
    args = ap.parse_args()
    server = args.server.resolve()
    load_zstd_dictionaries(server)
    result = {"server": str(server), "top": {}, "worlds": {}}

    print(f"\n=== {server}")
    top = sorted(((p.name + ("/" if p.is_dir() else ""), size(p)) for p in server.iterdir()), key=lambda x: -x[1])
    total = sum(s for _, s in top)
    print(f"total {human(total)}")
    for name, s in top[:15]:
        print(f"  {name:40} {human(s):>10}  {pct(s, total):>6}")
        result["top"][name] = s

    worlds = sorted(p for p in server.iterdir() if (p / "level.dat").is_file())
    for world in worlds:
        parts = world_parts(world)
        wtotal = sum(parts.values())
        print(f"\n=== world {world.name}: {human(wtotal)}")
        for name, s in parts.most_common(10):
            print(f"  {name:30} {human(s):>10}  {pct(s, wtotal):>6}")
        wres = {"size": wtotal, "parts": dict(parts), "layout": {}}
        for kind in ("region", "entities", "poi"):
            files = region_files(world, kind)
            if not files:
                continue
            l = layout(files)
            wasted = l["padding"] + l["free"]
            print(f"  [{kind}] files={l['files']} chunks={l['chunks']} size={human(l['bytes'])} useful={human(l['payload'])} "
                  f"padding={human(l['padding'])} free={human(l['free'])} wasted={pct(wasted, l['bytes'])} compression={l['compression']} oversized={l['external']}")
            wres["layout"][kind] = l
        c = content(world, args.samples)
        if c["chunks"]:
            n = c["chunks"]
            print(f"  chunks sampled={n}  avg raw={human(c['raw'] / n)}  avg zlib={human(c['zlib'] / n)}  "
                  f"virgin={pct(c['virgin'], n)}  air-only sections={pct(c['air'], c['sections'])}  status={dict(c['status'])}")
            print("  field weight (uncompressed):")
            for name, s in c["fields"].most_common(8):
                print(f"    {name:22} {pct(s, c['raw']):>6}")
            print("  inside sections:")
            for name, s in c["section_fields"].most_common(6):
                print(f"    {name:22} {pct(s, c['raw']):>6}")
            print("  estimated savings vs zlib on this data:")
            print(f"    no light            {saving(c['zlib'], c['no_light'])}")
            print(f"    no heightmaps       {saving(c['zlib'], c['no_heightmaps'])}")
            print(f"    no air sections     {saving(c['zlib'], c['no_air'])}")
            print(f"    all three           {saving(c['zlib'], c['all'])}")
            if zstandard:
                print(f"    zstd 3              {saving(c['zlib'], c['zstd3'])}")
                print(f"    zstd 19 (cold)      {saving(c['zlib'], c['zstd19'])}")
            else:
                print("    zstd                (pip install zstandard to measure)")
            print(f"    regenerate virgin   -{pct(c['virgin_z'], c['zlib'])} (costs worldgen CPU)")
            if "region" in wres["layout"]:
                l = wres["layout"]["region"]
                print(f"    no sectors          -{pct(l['padding'] + l['free'], l['bytes'])} of the .mca files")
            c["fields"] = dict(c["fields"]); c["section_fields"] = dict(c["section_fields"]); c["status"] = dict(c["status"])
            wres["content"] = c
        result["worlds"][world.name] = wres

    if args.json:
        args.json.write_text(json.dumps(result, indent=2))
        print(f"\nJSON written to {args.json}")


if __name__ == "__main__":
    sys.exit(main())
