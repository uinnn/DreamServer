"""Writes a map of the whole server (patches, classes, settings, systems) as notes of an Obsidian vault.

    python tools/obsidian_map.py "C:/path/to/vault"

Reads the repository only. Everything goes to the DreamServer folder of the vault and can be generated again at any time:
whatever is written under "## Minhas notas" in a note is kept.
"""
import collections
import hashlib
import json
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
API = ROOT / "paper-api/src/main/java"
SERVER = ROOT / "paper-server/src/main/java"
PATCHES = ROOT / "paper-server/patches"
FOLDER = "DreamServer"
MINE = "## Minhas notas"
MANIFEST = ".dreamserver-map.json"

# name -> (summary, document, feature patches, what belongs to it: package or package.Class prefixes)
SYSTEMS = {
    "Templates e configurações": ("Interruptores por mundo e globais, agrupados em templates prontos (survival, performance, prison...). "
        "O valor padrão de cada um é sempre o comportamento do Paper.", "TEMPLATES", [], ["template.", "config."]),
    "Armazenamento": ("Como os mundos são gravados no disco: compressão rápida, zstd com dicionários, o contêiner `.dreg` "
        "sem setores, camada fria, poda de chunks e o formato Lucid.", "STORAGE", [36], ["storage."]),
    "Rede": ("O que é enviado aos jogadores: compressão, mobs distantes, ordem dos chunks, chunks compartilhados, "
        "limite de banda, filtro de pacotes, envio agrupado, barra de localização e proteção contra conexões lentas e em excesso.", "NETWORK", [37, 38, 39, 45, 46], ["network."]),
    "Profiler": ("Mede o servidor por dentro: CPU, ticks, memória, rede, eventos e plugins, com página ao vivo, histórico "
        "e caixa-preta de lag.", "PROFILER", [], ["profiler."]),
    "Dados em blocos": ("Dados de plugins guardados em qualquer bloco, que acompanham o bloco.", "API", [43],
        ["api.data.", "world.BlockStore"]),
    "Mundos em memória": ("Mundos criados a partir de um modelo que vivem só na memória e guardam apenas o que mudou.",
        "MODELS", [40, 41], ["world.Instances", "world.MemoryStorage", "api.DreamInstance", "command.InstanceSubcommand"]),
    "Pré-geração e chunks": ("Gera terreno antes dos jogadores chegarem e traz ferramentas para refazer chunks.", "PREGEN", [],
        ["world.Pregen", "world.Chunk", "command.PregenSubcommand", "command.ChunkSubcommand"]),
    "Áreas e modelos": ("Salva uma área como modelo e a traz de volta: minas, arenas e spawns que se refazem sozinhos.",
        "MODELS", [42], ["world.Area", "world.ModelChange", "api.DreamArea", "command.ModelSubcommand"]),
    "Eventos": ("Eventos extras para plugins, além dos do Bukkit e do Paper.", None, [], ["api.event.", "event."]),
    "API para plugins": ("A porta de entrada dos plugins para os recursos do DreamServer.", "API", [], ["api.", "world.DreamApi"]),
    "Comandos": ("O comando `/dream` e os seus subcomandos.", None, [], ["command.", "ui."]),
    "Desempenho": ("Otimizações de mobs, blocos e memória no código do jogo.", "OPTIMIZATIONS", [], [""]),
}
DOCS = ["README", "API", "MODELS", "NETWORK", "OPTIMIZATIONS", "PREGEN", "PROFILER", "STORAGE", "TEMPLATES", "CONTRIBUTING"]
MODULES = {
    "paper-api": "API pública usada pelos plugins (`org.bukkit`, `io.papermc.paper`, `com.dreamserver.api`)",
    "paper-server": "O servidor: CraftBukkit, Paper, DreamServer e os patches sobre o código da Mojang",
    "paper-generator": "Gera partes da API a partir dos registros do jogo",
    "test-plugin": "Plugin de teste carregado pelo servidor de desenvolvimento",
    "profiler-web": "Página do Dream Profiler",
    "benchmark": "Medições antes/depois exigidas pela Regra 4",
    "tools": "Scripts de desenvolvimento, incluindo o gerador deste mapa",
    "start-scripts": "Scripts de início com as flags de JVM ajustadas",
}


def read(path):
    return path.read_text(encoding="utf-8", errors="replace")


def cell(text):
    return re.sub(r"\s+", " ", str(text)).replace("|", "\\|").replace("<", "\\<").strip()


def link(name, alias=None, table=False):
    return f"[[{name}{(chr(92) if table else '') + '|' + alias if alias else ''}]]"


def links(names):
    return "\n".join(f"- {link(n)}" for n in names) or "- nenhum"


def table(head, rows):
    return "\n".join(["| " + " | ".join(head) + " |", "|" + " --- |" * len(head)] + ["| " + " | ".join(r) + " |" for r in rows])


class Vault:
    def __init__(self, vault):
        self.base = vault / FOLDER
        self.files, self.names = {}, {}

    def note(self, folder, name, props, body):
        if name.lower() in self.names:
            raise SystemExit(f"two notes called {name!r}: {folder} and {self.names[name.lower()]}")
        self.names[name.lower()] = folder
        front = []
        for key, value in props.items():
            if isinstance(value, list):
                front.append(f"{key}:" + ("".join(f"\n  - {json.dumps(v, ensure_ascii=False)}" for v in value) or " []"))
            else:
                front.append(f"{key}: {json.dumps(value, ensure_ascii=False)}")
        text = "---\n" + "\n".join(front) + f"\n---\n\n{body.strip()}\n\n{MINE}\n"
        self.files[f"{folder}/{name}.md" if folder else f"{name}.md"] = text

    def save(self):
        self.base.mkdir(parents=True, exist_ok=True)
        manifest = self.base / MANIFEST
        old = set(json.loads(read(manifest))) if manifest.exists() else set()
        written = kept = 0
        for rel, text in self.files.items():
            path = self.base / rel
            if path.exists():
                before = read(path)
                if rel not in old:
                    raise SystemExit(f"{path} was not made by this script; move it and run again")
                if rel.endswith(".md") and MINE in before:
                    text = text.split(MINE)[0] + MINE + before.split(MINE, 1)[1]
                if before == text:
                    continue
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8", newline="\n")
            written += 1
        for rel in old - set(self.files):
            path = self.base / rel
            if not path.exists():
                continue
            if path.suffix == ".md" and read(path).partition(MINE)[2].strip():
                kept += 1  # no longer in the server, but has something written by hand
                print("kept, has your notes:", path)
            else:
                path.unlink()
        manifest.write_text(json.dumps(sorted(self.files), ensure_ascii=False, indent=0), encoding="utf-8")
        print(f"{len(self.files)} files, {written} written, {kept} old ones kept, in {self.base}")


def system_of(short):
    """com.dreamserver.<short> -> system; the first that matches wins."""
    return next(name for name, spec in SYSTEMS.items() if any(short.startswith(p) for p in spec[3]))


def javadoc(source, name):
    match = re.search(r"/\*\*((?:(?!\*/).)*)\*/\s*(?:@[\w.]+(?:\([^)]*\))?\s*)*(?:public |final |abstract |sealed |non-sealed |static )*"
                      r"(?:class|interface|enum|record|@interface) " + name + r"\b", source, re.S)
    if not match:
        return ""
    text = re.sub(r"^\s*\* ?", "", match[1], flags=re.M)
    text = re.split(r"^\s*@\w+", text, flags=re.M)[0]
    text = re.sub(r"\{@(?:link|linkplain|code|literal)\s+([^}]*)\}", lambda m: f"`{m[1].strip()}`", text)
    text = re.sub(r"</?(?:p|ul|ol|li|pre|b|i|code|br)\s*/?>", "", text)
    return re.sub(r"\s*\n\s*", " ", text).replace("<", "\\<").strip()


def references(text, package, classes):
    found = {f"{m}" for m in re.findall(r"com\.dreamserver\.((?:[a-z]\w*\.)*[A-Z]\w*)", text)} & classes.keys()
    for star in re.findall(r"import (?:static )?com\.dreamserver\.([\w.]*?)\.?\*;", text):
        found |= {c for c in classes if c.rpartition(".")[0] == star and re.search(rf"\b{classes[c]['name']}\b", text)}
    if package is not None:
        code = re.sub(r"/\*.*?\*/|//[^\n]*", "", text, flags=re.S)
        words = set(re.findall(r"\b[A-Z]\w*", code))
        found |= {c for c in classes if c.rpartition(".")[0] == package and classes[c]["name"] in words}
    return found


def load_classes():
    classes = {}
    for side, base in (("api", API), ("server", SERVER)):
        for path in sorted((base / "com/dreamserver").rglob("*.java")):
            short = ".".join(path.relative_to(base / "com/dreamserver").with_suffix("").parts)
            if path.stem == "package-info":
                continue
            source = read(path)
            classes[short] = dict(name=path.stem, side=side, path=path, source=source, lines=source.count("\n"),
                                  doc=javadoc(source, path.stem), system=system_of(short), users=set(), patches=set())
    for short, c in classes.items():
        c["uses"] = references(c["source"], short.rpartition(".")[0], classes) - {short}
    for short, c in classes.items():
        for used in c["uses"]:
            classes[used]["users"].add(short)
    return classes


def reasons(lines, who):
    found = collections.Counter()
    for line in lines:
        for match in re.findall(rf"{who} (?:start |end )?- ([^;\n]+)", line):
            found[re.sub(r"\s*\*/.*", "", match).strip()] += 1
    return found


def load_patches(classes):
    """Returns the per-file patches by patched file, and the feature patches."""
    sources, features = {}, []
    for path in sorted((PATCHES / "sources").rglob("*.patch")):
        lines = read(path).splitlines()
        added = [l for l in lines if l.startswith("+") and not l.startswith("+++")]
        file = path.relative_to(PATCHES / "sources").as_posix()[:-6]
        sources[file] = dict(path=path, added=len(added), hunks=sum(l.startswith("@@") for l in lines),
                             removed=sum(l.startswith("-") and not l.startswith("---") for l in lines),
                             dream=reasons(added, "DreamServer"), is_dream=any("dreamserver" in l.lower() for l in added),
                             paper=reasons(added, "Paper"), other=reasons(added, "(?:CraftBukkit|Spigot)"),
                             uses=references("\n".join(added), None, classes), features=[])
    for path in sorted((PATCHES / "features").glob("*.patch")):
        text = read(path)
        head, _, diff = text.partition("\ndiff --git ")
        message = head.partition("Subject: ")[2].partition("\n\n")
        files = re.findall(r"^diff --git a/(\S+) b/", "diff --git " + diff, re.M)
        added = [l for l in diff.splitlines() if l.startswith("+") and not l.startswith("+++")]
        number, _, title = path.stem.partition("-")
        features.append(dict(path=path, number=int(number), name=f"{number} {title.replace('-', ' ').replace('.', ' ')}",
                             subject=re.sub(r"^\[PATCH\] ", "", " ".join(message[0].split())), files=files,
                             body=re.split(r"^---$|^diff ", message[2], flags=re.M)[0].strip(), added=len(added),
                             dream="DreamServer" in title, uses=references("\n".join(added), None, classes)))
    for feature in features:
        for file in feature["files"]:
            if file in sources:
                sources[file]["features"].append(feature["name"])
    # File names repeat between packages; notes need one name each, ignoring case.
    count = collections.Counter(Path(f).name.lower() for f in sources)
    for file, p in sources.items():
        parts = file[:-5].split("/") if file.endswith(".java") else file.split("/")
        p["name"] = "patch " + (parts[-1] if count[Path(file).name.lower()] == 1 else " ".join(parts[-3:])).replace(".", " ")
    return sources, features


def load_settings():
    found = []
    for scope, file in (("por mundo", "WorldSettings"), ("servidor", "GlobalSettings")):
        source = read(SERVER / f"com/dreamserver/template/{file}.java")
        for match in re.finditer(r"@Setting\((.*?)\)\s*\n\s*public\s+(?:volatile\s+)?([\w<>, ]+?)\s+(\w+)\s*=\s*(.*?);", source, re.S):
            args = match[1]
            key = re.search(r'(?:value\s*=\s*)?"([^"]+)"', args)[1]
            text = re.search(r'description\s*=\s*((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+)', args, re.S)
            text = "".join(re.findall(r'"((?:[^"\\]|\\.)*)"', text[1])).replace('\\"', '"') if text else ""
            found.append(dict(key=key, text=text, type=match[2], default=match[4].strip(), scope=scope,
                              restart="restart = true" in args, owner=file))
        total = len(re.findall(r"^\s*@Setting\(", source, re.M))
        if total != sum(s["owner"] == file for s in found):
            raise SystemExit(f"{file}: {total} settings, read {sum(s['owner'] == file for s in found)}")
    return found


def load_templates():
    source = read(SERVER / "com/dreamserver/template/BuiltinTemplates.java")
    result = {}
    for key, body in re.findall(r'TEMPLATES\.put\("([^"]+)", """\n(.*?)"""\)', source, re.S):
        lines = body.split("\n")
        indent = min(len(l) - len(l.lstrip()) for l in lines if l.strip())
        body = "\n".join(l[indent:] for l in lines).rstrip()
        parent = re.search(r"^extends:\s*(\S+)", body, re.M)
        text = re.search(r"^description:\s*(.+)", body, re.M)
        result[key] = dict(body=body, parent=parent and parent[1], text=text[1] if text else "")
    return result


def canvas(classes, sources, features):
    nodes, edges = [], []

    def ident(text):
        return hashlib.sha256(text.encode()).hexdigest()[:16]

    def add(key, kind, x, y, w, h, color=None, **more):
        nodes.append(dict(id=ident(key), type=kind, x=x, y=y, width=w, height=h, **({"color": color} if color else {}), **more))

    def edge(a, b, text=None, sides=("bottom", "top")):
        edges.append(dict(id=ident(f"{a}>{b}"), fromNode=ident(a), toNode=ident(b), fromSide=sides[0], toSide=sides[1],
                          **({"label": text} if text else {})))

    def row(group, label, y, names, color, height=240):
        width = 360
        start = -(len(names) * (width + 40) - 40) // 2
        add(group, "group", start - 40, y - 40, len(names) * (width + 40) + 40, height + 80, color, label=label)
        for i, name in enumerate(names):
            add(name, "file", start + i * (width + 40), y, width, height, color, file=f"{FOLDER}/Sistemas/{name}.md")

    add("users", "text", -700, -900, 400, 110, "3", text="## Dono do servidor\nComandos, templates e `dream.yml`")
    add("plugins", "text", 300, -900, 400, 110, "3", text="## Plugins\nBukkit, Paper e a API do DreamServer")
    row("entry", "Portas de entrada", -660, ["Comandos", "Templates e configurações", "API para plugins", "Eventos"], "5")
    row("world", "Mundo", -220, ["Áreas e modelos", "Mundos em memória", "Dados em blocos", "Pré-geração e chunks"], "4")
    row("engine", "Motor", 220, ["Armazenamento", "Rede", "Desempenho", "Profiler"], "6")
    own = sum(f["dream"] for f in features)
    add("features", "text", -820, 680, 500, 170, "2", text=f"## Patches de feature\n{len(features)} no total, {own} do DreamServer\n\n"
        "[[Patches de feature]]")
    add("sources", "text", -250, 680, 500, 170, "2", text=f"## Patches por arquivo\n{len(sources)} arquivos da Mojang alterados, "
        f"{sum(p['is_dream'] for p in sources.values())} pelo DreamServer\n\n[[Patches por arquivo]]")
    add("modules", "text", 320, 680, 500, 170, "2", text="## Módulos\nPaper API, servidor, gerador e ferramentas\n\n[[Módulos e pacotes]]")
    add("mojang", "text", -250, 980, 500, 110, "1", text="## Minecraft 26.3 (Mojang)\nO código original, antes dos patches")
    edge("users", "entry")
    edge("plugins", "entry")
    edge("entry", "world", "usam")
    edge("world", "engine", "apoiam-se em")
    edge("engine", "features", "entra no jogo por")
    edge("engine", "sources", "entra no jogo por")
    edge("engine", "modules", "vive em")
    edge("features", "mojang", "alteram")
    edge("sources", "mojang", "alteram")
    return json.dumps(dict(nodes=nodes, edges=edges), ensure_ascii=False, indent=1)


def base_file(tag, views):
    """views: (name, columns, extra filter, group, sort, direction)"""
    out = ["filters:", "  and:", f"    - 'file.hasTag(\"{tag}\")'", f"    - 'file.inFolder(\"{FOLDER}\")'", "views:"]
    for name, columns, extra, group, sort, direction in views:
        out += ["  - type: table", f'    name: "{name}"']
        if extra:
            out += ["    filters:", "      and:", f"        - '{extra}'"]
        if group:
            out += ["    groupBy:", f"      property: {group}", "      direction: ASC"]
        out += ["    order:"] + [f"      - {c}" for c in columns]
        out += ["    sort:", f"      - property: {sort}", f"        direction: {direction}"]
    return "\n".join(out) + "\n"


def build(vault):
    out = Vault(vault)
    classes = load_classes()
    sources, features = load_patches(classes)
    settings, templates = load_settings(), load_templates()
    title = {short: "classe " + c["name"] for short, c in classes.items()}
    uri = ROOT.as_uri()

    def repo(path):
        rel = path.relative_to(ROOT).as_posix()
        return f"[{rel}]({uri}/{rel.replace(' ', '%20')})"

    hooks = {}
    for base in (API, SERVER):
        for path in sorted(base.rglob("*.java")):
            if "dreamserver" in path.parts:
                continue
            text = read(path)
            if "DreamServer" in text or "com.dreamserver" in text:
                hooks[path] = dict(uses=references(text, None, classes), why=reasons(text.splitlines(), "DreamServer"))

    for p in [*sources.values(), *features]:
        for used in p["uses"]:
            classes[used]["patches"].add(p["name"])

    # ---- classes
    for short, c in classes.items():
        callers = [path for path, h in hooks.items() if short in h["uses"]]
        out.note("Classes/" + short.rpartition(".")[0].replace(".", "/") if "." in short else "Classes", title[short], {
            "tags": ["dreamserver/classe"], "sistema": link(c["system"]), "lado": c["side"],
            "pacote": ("com.dreamserver." + short).rpartition(".")[0], "linhas": c["lines"], "usada_por": len(c["users"]),
            "patches": len(c["patches"])}, f"""# {c['name']}

{c['doc'] or '*Sem descrição no código.*'}

Sistema: {link(c['system'])}
Arquivo: {repo(c['path'])}

## Usa
{links(sorted(title[u] for u in c['uses']))}

## Usada por
{links(sorted(title[u] for u in c['users']))}

## Chamada pelo código do jogo
{links(sorted(c['patches']))}

## Chamada pelo Paper e CraftBukkit
{chr(10).join('- ' + repo(p) for p in callers) or '- nenhum'}
""")

    # ---- patches
    for file, p in sources.items():
        systems = sorted({classes[u]["system"] for u in p["uses"]})
        folder = "/".join(file.split("/")[:-1])
        marks = []
        for who, found in (("DreamServer", p["dream"]), ("Paper", p["paper"]), ("CraftBukkit e Spigot", p["other"])):
            if found:
                marks.append(f"## Mudanças: {who}\n" + "\n".join(f"- {cell(r)}" for r in found))
        out.note("Patches/Por arquivo/" + folder, p["name"], {
            "tags": ["dreamserver/patch"], "arquivo": file, "pacote": folder.replace("/", "."), "dreamserver": p["is_dream"],
            "adicionadas": p["added"], "removidas": p["removed"], "trechos": p["hunks"], "features": len(p["features"]),
            "sistemas": [link(s) for s in systems]}, f"""# {file.split('/')[-1]}

`{file}` — {p['hunks']} trechos, +{p['added']} −{p['removed']} linhas.
Patch: {repo(p['path'])}

{(chr(10) * 2).join(marks) or '*O patch não traz comentários com o motivo das mudanças.*'}

## Classes do DreamServer chamadas
{links(sorted(title[u] for u in p['uses']))}

## Patches de feature que também mexem aqui
{links(p['features'])}
""")
    for f in features:
        out.note("Patches/Features", f["name"], {
            "tags": ["dreamserver/feature"], "numero": f["number"], "dreamserver": f["dream"], "arquivos": len(f["files"]),
            "adicionadas": f["added"], "sistemas": [link(s) for s in sorted({classes[u]["system"] for u in f["uses"]} |
                {n for n, spec in SYSTEMS.items() if f["number"] in spec[2] and f["dream"]})]}, f"""# {cell(f['subject'])}

Patch: {repo(f['path'])}

{f['body'].replace('<', chr(92) + '<')}

## Classes do DreamServer chamadas
{links(sorted(title[u] for u in f['uses']))}

## Arquivos alterados
{chr(10).join('- ' + (link(sources[x]['name'], x.split('/')[-1]) if x in sources else f'`{x}`') for x in f['files'])}
""")

    # ---- settings and templates
    groups = collections.defaultdict(list)
    for s in settings:
        groups[s["key"].split(".")[0]].append(s)
    for group, items in sorted(groups.items()):
        out.note("Configurações", "config " + group, {
            "tags": ["dreamserver/config"], "chaves": len(items), "escopo": sorted({s["scope"] for s in items})}, f"""# {group}

Sistema: {link('Templates e configurações')}

""" + table(["Chave", "Padrão", "Escopo", "Reinício", "O que faz"],
            [[f"`{s['key']}`", f"`{cell(s['default'])}`", s["scope"], "sim" if s["restart"] else "", cell(s["text"])] for s in items]))
    for key, t in templates.items():
        out.note("Configurações/Templates", "template " + key, {"tags": ["dreamserver/template"], "herda": t["parent"] or ""},
                 f"# {key}\n\n{t['text']}\n\n" + (f"Herda de {link('template ' + t['parent'])}\n\n" if t["parent"] in templates else "")
                 + f"```yaml\n{t['body']}\n```")

    # ---- documents of the repository
    for doc in DOCS:
        out.note("Documentos", "doc " + doc, {"tags": ["dreamserver/doc"]},
                 f"> [!info] Cópia de {doc}.md\n> Edite o original em {repo(ROOT / (doc + '.md'))}.\n\n" + read(ROOT / f"{doc}.md"))

    # ---- systems
    for name, (text, doc, _, _) in SYSTEMS.items():
        own = {s: c for s, c in classes.items() if c["system"] == name}
        near = collections.Counter(classes[u]["system"] for c in own.values() for u in c["uses"] if classes[u]["system"] != name)
        touching = [f["name"] for f in features if any(u in own for u in f["uses"]) or (f["dream"] and f["number"] in SYSTEMS[name][2])]
        patched = sorted(p["name"] for p in sources.values() if any(u in own for u in p["uses"]))
        extra = ""
        if name == "Templates e configurações":
            extra = "\n## Categorias\n" + links("config " + g for g in sorted(groups)) + "\n\n## Templates prontos\n" + links("template " + t for t in templates) + "\n"
        if name == "Desempenho":
            rest = sorted((p["name"], r) for p in sources.values() for r in p["dream"] if not p["uses"])
            extra = "\n## Mudanças feitas direto no código do jogo\n\n" + table(["Patch", "Motivo"], [[link(n), cell(r)] for n, r in rest]) + "\n"
        rows = [[link(title[s], c["name"], True), c["side"], str(c["lines"]), cell(c["doc"].split(". ")[0])] for s, c in sorted(own.items())]
        out.note("Sistemas", name, {"tags": ["dreamserver/sistema"], "classes": len(own), "linhas": sum(c["lines"] for c in own.values()),
                                    "patches": len(patched) + len(touching)}, f"""# {name}

{text}

{'Documento completo: ' + link('doc ' + doc) if doc else ''}

## Classes

{table(['Classe', 'Lado', 'Linhas', 'Descrição'], rows)}
{extra}
## Onde entra no código do jogo
{links(touching + patched)}

## Depende de
{chr(10).join(f'- {link(n)} ({k} usos)' for n, k in sorted(near.items(), key=lambda e: (-e[1], e[0]))) or '- nenhum outro sistema'}
""")

    # ---- indexes
    out.note("Patches", "Patches de feature", {"tags": ["dreamserver/indice"]}, "# Patches de feature\n\nMudanças grandes, aplicadas em "
             "ordem depois dos patches por arquivo.\n\n" + table(["Patch", "Origem", "Arquivos", "Linhas +"],
             [[link(f["name"]), "**DreamServer**" if f["dream"] else "Paper", str(len(f["files"])), str(f["added"])] for f in features]))
    packages = collections.defaultdict(list)
    for file, p in sources.items():
        packages["/".join(file.split("/")[:-1]) or "/"].append(p)
    out.note("Patches", "Patches por arquivo", {"tags": ["dreamserver/indice"]}, "# Patches por arquivo\n\nUm patch para cada arquivo da "
             f"Mojang alterado: {len(sources)} no total. A tabela [[Patches.base]] permite filtrar e ordenar todos.\n\n"
             "## Alterados pelo DreamServer\n\n" + table(["Patch", "Motivos"], [[link(p["name"]), cell("; ".join(p["dream"]) or "-")]
             for p in sources.values() if p["is_dream"]]) + "\n\n## Todos, por pacote\n\n" + "\n\n".join(
             f"> [!note]- {k.replace('/', '.')} ({len(v)})\n" + "\n".join(f"> - {link(p['name'])}" for p in v) for k, v in sorted(packages.items())))
    out.note("", "Ganchos no Paper e CraftBukkit", {"tags": ["dreamserver/indice"]}, "# Ganchos no Paper e CraftBukkit\n\nArquivos do Paper, "
             "fora dos patches, que o DreamServer altera.\n\n" + "\n\n".join(f"## {path.stem}\n{repo(path)}\n\n"
             + "\n".join(f"- {cell(r)}" for r in h["why"]) + ("\n\nChama:\n" + links(sorted(title[u] for u in h["uses"])) if h["uses"] else "")
             for path, h in hooks.items()))
    body = "# Módulos e pacotes\n\n" + table(["Pasta", "Para que serve"], [[f"`{m}`", t] for m, t in MODULES.items() if (ROOT / m).is_dir()])
    for label, base in (("paper-api", API), ("paper-server (fora dos patches)", SERVER)):
        count = collections.Counter()
        for path in base.rglob("*.java"):
            count[".".join(path.relative_to(base).parts[:-1][:4])] += 1
        body += f"\n\n## Pacotes de {label}\n\n" + table(["Pacote", "Arquivos"], [[f"`{k}`", str(v)] for k, v in count.most_common()])
    out.note("", "Módulos e pacotes", {"tags": ["dreamserver/indice"]}, body)
    log = subprocess.run(["git", "log", "--no-merges", "--format=%h%x09%ad%x09%s", "--date=short", "upstream/main..HEAD"], cwd=ROOT,
                         capture_output=True, check=True).stdout.decode("utf-8", "replace")
    out.note("", "Histórico de commits", {"tags": ["dreamserver/indice"]}, "# Histórico de commits\n\nCommits que estão no DreamServer e não "
             "em `upstream/main`, inclusive correções trazidas do Paper.\n\n" + table(["Commit", "Data", "Assunto"],
             [[f"`{a}`", b, cell(c)] for a, b, c in (l.split("\t", 2) for l in log.splitlines())]))
    out.note("", "Início DreamServer", {"tags": ["dreamserver/indice"]}, f"""# DreamServer

Fork do Paper, fixo no Minecraft 26.3. Comece pelo desenho: [[Mapa do servidor.canvas]].

## Sistemas

{table(['Sistema', 'O que é'], [[link(n), cell(s[0])] for n, s in SYSTEMS.items()])}

## Código e patches
- [[Patches de feature]]: {len(features)}, sendo {sum(f['dream'] for f in features)} do DreamServer
- [[Patches por arquivo]]: {len(sources)}, sendo {sum(p['is_dream'] for p in sources.values())} alterados pelo DreamServer
- [[Ganchos no Paper e CraftBukkit]]: {len(hooks)} arquivos
- [[Módulos e pacotes]]
- [[Histórico de commits]]

## Tabelas para filtrar e ordenar
- [[Patches.base]]
- [[Classes.base]]: {len(classes)} classes próprias
- [[Configurações.base]]: {len(settings)} chaves em {len(groups)} categorias

## Documentos
{links('doc ' + d for d in DOCS)}

> [!tip] Visão de grafo
> Com todos os patches o grafo fica carregado. Cole um destes no campo de busca do grafo:
> - Só sistemas e classes: `tag:#dreamserver/sistema OR tag:#dreamserver/classe`
> - O que o DreamServer muda no jogo: `tag:#dreamserver/sistema OR tag:#dreamserver/feature OR ["dreamserver":true]`

> [!info] Atualizar o mapa
> Rode `python tools/obsidian_map.py "<pasta do vault>"` na pasta do projeto. As notas são refeitas, mas o que você escrever em
> "Minhas notas" fica.
""")

    out.files["Mapa do servidor.canvas"] = canvas(classes, sources, features)
    columns = ["file.name", "pacote", "adicionadas", "removidas", "trechos", "sistemas"]
    out.files["Patches.base"] = base_file("dreamserver/patch", [
        ("Do DreamServer", columns, "dreamserver == true", None, "adicionadas", "DESC"),
        ("Todos", columns + ["dreamserver"], None, None, "adicionadas", "DESC")])
    columns = ["file.name", "sistema", "lado", "linhas", "usada_por", "patches"]
    out.files["Classes.base"] = base_file("dreamserver/classe", [
        ("Por sistema", columns, None, "sistema", "linhas", "DESC"), ("Maiores", columns, None, None, "linhas", "DESC")])
    out.files["Configurações.base"] = base_file("dreamserver/config", [
        ("Categorias", ["file.name", "chaves", "escopo"], None, None, "chaves", "DESC")])
    out.save()


if __name__ == "__main__":
    if len(sys.argv) != 2 or not (Path(sys.argv[1]) / ".obsidian").is_dir():
        raise SystemExit(__doc__ + "\nThe argument has to be an existing vault.")
    build(Path(sys.argv[1]))
