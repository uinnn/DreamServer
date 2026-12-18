// Exact server timings (phase 3): tick stages, entities, block entities, heat map, plugins and chunk IO.
const esc = (s) => String(s ?? "").replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);
const fmt = (n, d = 1) => (n == null || isNaN(n) ? "–" : Number(n).toLocaleString("pt-BR", { maximumFractionDigits: d, minimumFractionDigits: 0 }));
const pct = (f, d = 1) => fmt(f * 100, d) + "%";
const card = (title, body, extra = "", id = "") =>
  `<div class="card"${id ? ` id="${id}"` : ""}><h2>${title}${extra ? `<small>${extra}</small>` : ""}</h2>${body}</div>`;
const bar = (f, color = "") => `<div class="bar"><i style="width:${Math.min(100, Math.max(0, f * 100))}%${color ? ";background:" + color : ""}"></i></div>`;
const short = (id) => String(id).replace(/^minecraft:/, "");
/** ms per tick: totals were measured on one tick in `every`. */
const perTick = (t, nanos) => nanos / 1e6 / Math.max(1, t.sampledTicks);
const ms = (v) => (v >= 100 ? fmt(v, 0) : v >= 1 ? fmt(v, 2) : fmt(v, 3)) + " ms";
const us = (nanos) => (nanos >= 1e6 ? fmt(nanos / 1e6, 2) + " ms" : fmt(nanos / 1e3, 1) + " µs");

export function hasTimings(r) {
  return !!(r.timings && r.timings.sampledTicks);
}

/** Every chunk of every world with its cost in ms per tick. */
export function hotChunks(r) {
  const t = r.timings;
  const out = [];
  for (const w of t.worlds) for (const [x, z, en, bn, et, bt] of w.chunks) out.push({ world: w.name, x, z, ms: perTick(t, en + bn), entityMs: perTick(t, en), blockMs: perTick(t, bn), entities: et / t.sampledTicks, blocks: bt / t.sampledTicks });
  return out.sort((a, b) => b.ms - a.ms);
}

export function renderTimings(r) {
  const t = r.timings;
  const tickMs = perTick(t, t.stages.nanos[0] || 0) * (t.stages.ticks ? t.sampledTicks / t.stages.ticks : 1);
  const mspt = r.ticks.avg / 1000;
  const base = Math.max(mspt, 0.001);

  // ---- stages: tree table, children sorted by cost
  const st = t.stages, kids = st.name.map(() => []);
  for (let i = 1; i < st.name.length; i++) kids[st.parent[i]].push(i);
  const stageMs = (i) => st.nanos[i] / 1e6 / Math.max(1, st.ticks);
  const rows = [];
  const walk = (node, depth) => {
    for (const k of kids[node].sort((a, b) => st.nanos[b] - st.nanos[a])) {
      const v = stageMs(k);
      if (v < 0.005 || st.name[k] === "nextTickWait") continue;
      rows.push(`<tr class="${depth > 1 ? "sub" : ""}"><td style="padding-left:${8 + depth * 16}px">${esc(stageName(st.name[k]))}</td>
        <td class="num">${ms(v)}</td><td>${bar(v / base)}</td><td class="num muted">${fmt(st.calls[k] / Math.max(1, st.ticks), 0)}×</td></tr>`);
      if (depth < 6) walk(k, depth + 1);
    }
  };
  walk(0, 0);
  const stages = `<div class="scroll tall"><table><tr><th>Etapa</th><th class="num">Por tick</th><th>Parte do tick</th><th class="num">Vezes/tick</th></tr>${rows.join("")}</table></div>
    <p class="muted small">Zonas que o próprio Minecraft marca no tick. Tempo médio por tick, medido em ${fmt(t.sampledTicks, 0)} ticks (1 a cada ${t.every}).</p>`;

  // ---- per world: entity and block entity types, worst objects
  const worlds = t.worlds.map((w, wi) => {
    const types = (list, label) => `<div class="scroll"><table><tr><th>${label}</th><th class="num">Por tick</th><th class="num">Quantos</th><th class="num">Cada um</th><th class="num">Pior</th><th>Parte do tick</th></tr>${list.slice(0, 40).map(([type, nanos, calls, max]) => {
      const v = perTick(t, nanos), n = calls / t.sampledTicks;
      return `<tr><td>${esc(short(type))}</td><td class="num">${ms(v)}</td><td class="num">${fmt(n, n < 10 ? 1 : 0)}</td><td class="num">${us(nanos / Math.max(1, calls))}</td><td class="num">${us(max)}</td><td>${bar(v / base)}</td></tr>`;
    }).join("") || "<tr><td class='muted' colspan='6'>Nada medido.</td></tr>"}</table></div>`;
    const worst = (list, isEntity) => `<div class="scroll"><table><tr><th>${isEntity ? "Entidade" : "Bloco"}</th><th>Onde</th><th class="num">Por tick</th><th class="num">Pior</th><th></th></tr>${list.slice(0, 50).map((e) => {
      const [type, a, b, c, d, nanos, calls, max] = isEntity ? e : [e[0], null, e[1], e[2], e[3], e[4], e[5], e[6]];
      const [x, y, z] = isEntity ? [b, c, d] : [b, c, d];
      const cmd = `/execute in ${worldKey(w.name)} run tp @s ${x} ${y + (isEntity ? 0 : 1)} ${z}`;
      return `<tr><td>${esc(short(type))}</td><td class="mono">${x} ${y} ${z}</td><td class="num">${us(nanos / Math.max(1, t.sampledTicks))}</td><td class="num">${us(max)}</td>
        <td><button class="btn tiny copy" type="button" data-copy="${esc(cmd)}" title="${esc(cmd)}">copiar tp</button></td></tr>`;
    }).join("") || "<tr><td class='muted' colspan='5'>Nada medido.</td></tr>"}</table></div>`;
    return `<div class="world-block" data-world="${wi}">
      <h3 class="wname">${esc(w.name)} <span class="muted small">${fmt(w.entityCount, 0)} entidades e ${fmt(w.blockCount, 0)} block entities medidas</span></h3>
      <div class="grid g2">
        ${card("Entidades por tipo", types(w.entityTypes, "Tipo"), "tempo de tick")}
        ${card("Block entities por tipo", types(w.blockTypes, "Tipo"), "tempo de tick")}
        ${card("Entidades mais pesadas", worst(w.entities, true), "clique para copiar o tp")}
        ${card("Block entities mais pesadas", worst(w.blocks, false), "hoppers, fornalhas, spawners…")}
      </div></div>`;
  }).join("");

  // ---- heat map
  const heat = card("Mapa de calor dos chunks", `
      <div class="flame-bar"><select id="heat-world" aria-label="Mundo">${t.worlds.map((w, i) => `<option value="${i}">${esc(w.name)}</option>`).join("")}</select>
        <div class="seg"><button class="on" data-heat="all" type="button">Tudo</button><button data-heat="entity" type="button">Entidades</button><button data-heat="block" type="button">Block entities</button></div>
        <span class="muted small" id="heat-info">Passe o mouse num chunk. Clique para copiar o tp.</span></div>
      <canvas id="heat" class="heat"></canvas>
      <div class="heat-legend"><span>barato</span><i></i><span>caro</span></div>`, "custo de tick por chunk (16×16)");

  // ---- plugins
  const listeners = t.listeners.length
    ? `<div class="scroll"><table><tr><th>Plugin</th><th>Evento</th><th>Listener</th><th class="num">Por tick</th><th class="num">Chamadas/tick</th><th class="num">Média</th><th class="num">Pior</th></tr>${t.listeners.slice(0, 80).map(([plugin, event, listener, priority, nanos, calls, max]) =>
      `<tr><td><b>${esc(plugin)}</b></td><td>${esc(event)} <span class="muted small">${esc(priority.toLowerCase())}</span></td><td class="mono name">${esc(listener.split(".").pop())}</td>
        <td class="num">${ms(perTick(t, nanos))}</td><td class="num">${fmt(calls / t.sampledTicks, 1)}</td><td class="num">${us(nanos / Math.max(1, calls))}</td><td class="num">${us(max)}</td></tr>`).join("")}</table></div>`
    : "<p class='muted'>Nenhum evento síncrono de plugin foi chamado nos ticks medidos.</p>";
  const tasks = t.tasks.length
    ? `<div class="scroll"><table><tr><th>Plugin</th><th>Tarefa</th><th class="num">Por tick</th><th class="num">Execuções</th><th class="num">Média</th><th class="num">Pior</th></tr>${t.tasks.slice(0, 60).map(([plugin, task, nanos, calls, max]) =>
      `<tr><td><b>${esc(plugin)}</b></td><td class="mono name">${esc(task.split(".").pop())}</td><td class="num">${ms(perTick(t, nanos))}</td><td class="num">${fmt(calls, 0)}</td><td class="num">${us(nanos / Math.max(1, calls))}</td><td class="num">${us(max)}</td></tr>`).join("")}</table></div>`
    : "<p class='muted'>Nenhuma tarefa síncrona de plugin rodou nos ticks medidos.</p>";
  const pluginTotals = new Map();
  for (const [plugin, , , , nanos] of t.listeners) pluginTotals.set(plugin, (pluginTotals.get(plugin) || 0) + nanos);
  for (const [plugin, , nanos] of t.tasks) pluginTotals.set(plugin, (pluginTotals.get(plugin) || 0) + nanos);
  const totals = [...pluginTotals.entries()].sort((a, b) => b[1] - a[1]);
  const pluginSummary = totals.length
    ? `<table><tr><th>Plugin</th><th class="num">Por tick</th><th>Parte do tick</th></tr>${totals.slice(0, 20).map(([p, nanos]) =>
      `<tr><td><b>${esc(p)}</b></td><td class="num">${ms(perTick(t, nanos))}</td><td>${bar(perTick(t, nanos) / base, "var(--c2)")}</td></tr>`).join("")}</table>`
    : "<p class='muted'>Nenhum plugin rodou código na thread principal durante os ticks medidos.</p>";

  // ---- chunk IO
  const labels = { read: "Ler do disco", decode: "Descomprimir e interpretar o NBT", syncRead: "Ler e interpretar (leitura direta)", parse: "Montar o chunk (carregar)", snapshot: "Copiar o chunk para salvar", serialize: "Gerar o NBT", compress: "Comprimir", write: "Gravar no disco" };
  const io = Object.keys(t.chunkIo).length
    ? `<table><tr><th>Etapa</th><th class="num">Vezes</th><th class="num">Média</th><th class="num">Pior</th><th class="num">Total</th></tr>${Object.entries(t.chunkIo).map(([kind, [nanos, calls, max]]) =>
      `<tr><td>${esc(labels[kind] || kind)}</td><td class="num">${fmt(calls, 0)}</td><td class="num">${us(nanos / Math.max(1, calls))}</td><td class="num">${us(max)}</td><td class="num">${ms(nanos / 1e6)}</td></tr>`).join("")}</table>
      <p class="muted small">Inclui os arquivos de entidades e de pontos de interesse. No formato Lucid, "ler do disco" já descomprime e decodifica o chunk. Leitura e gravação rodam fora da thread principal; "copiar o chunk" roda nela ao salvar.</p>`
    : "<p class='muted'>Nenhum chunk foi lido ou salvo durante a sessão.</p>";

  void tickMs;
  return `
    <section class="block" id="stages"><h1>Tick por dentro</h1><div class="grid g2">${card("Etapas do tick", stages, `MSPT médio ${ms(mspt)}`)}${heat}</div></section>
    <section class="block" id="entities"><h1>Entidades e block entities</h1>${worlds}</section>
    <section class="block" id="plugins"><h1>Plugins (tempo exato)</h1><div class="grid g2">${card("Total por plugin", pluginSummary, "eventos + tarefas")}${card("Tarefas agendadas", tasks)}</div>
      <div style="margin-top:14px">${card("Eventos (listeners)", listeners, `${t.listeners.length} listeners medidos`)}</div></section>
    <section class="block" id="chunkio"><h1>Chunks: carregar e salvar</h1>${card("Leitura e gravação de chunks", io, "todas as threads")}</section>`;
}

function stageName(name) {
  const map = { levels: "Mundos", entities: "Entidades", blockEntities: "Block entities", chunkSource: "Chunks", connection: "Rede (pacotes)", players: "Jogadores", tick: "Tick", "send chunks": "Envio de chunks", checkDespawn: "Despawn", raid: "Raids", tickPending: "Ticks agendados (blocos/fluidos)", weather: "Clima", "world border": "Borda do mundo", commandFunctions: "Funções", clocks: "Relógios", spawner: "Spawners", chunks: "Chunks" };
  const world = name.match(/^ServerLevel\[(.+)\] (.+)$/);
  if (world) return `Mundo ${world[1]}`;
  return map[name] ? `${map[name]} (${name})` : name;
}

function worldKey(name) {
  if (name.endsWith("_nether")) return "minecraft:the_nether";
  if (name.endsWith("_the_end")) return "minecraft:the_end";
  return "minecraft:overworld";
}

/** Binds the heat map and copy buttons; call after the HTML is in the page. */
export function bindTimings(r, tip) {
  const t = r.timings;
  document.querySelectorAll("button.copy").forEach((b) => b.addEventListener("click", async (e) => {
    e.stopPropagation();
    try { await navigator.clipboard.writeText(b.dataset.copy); b.textContent = "copiado!"; } catch { b.textContent = "copie: " + b.dataset.copy; }
    setTimeout(() => { b.textContent = "copiar tp"; }, 1500);
  }));
  const canvas = document.getElementById("heat");
  if (!canvas) return;
  const select = document.getElementById("heat-world");
  let mode = "all";
  let cells = [];
  const value = (c) => (mode === "entity" ? c[2] : mode === "block" ? c[3] : c[2] + c[3]);
  const draw = () => {
    const w = t.worlds[+select.value];
    const chunks = w ? w.chunks.filter((c) => value(c) > 0) : [];
    const width = canvas.clientWidth || 600;
    if (!chunks.length) {
      canvas.width = width; canvas.height = 60; canvas.style.height = "60px";
      const g = canvas.getContext("2d"); g.fillStyle = getComputedStyle(document.documentElement).getPropertyValue("--muted"); g.font = "12px sans-serif"; g.fillText("Nada medido neste mundo.", 10, 30);
      cells = []; return;
    }
    let minX = Infinity, maxX = -Infinity, minZ = Infinity, maxZ = -Infinity, max = 0;
    for (const c of chunks) { minX = Math.min(minX, c[0]); maxX = Math.max(maxX, c[0]); minZ = Math.min(minZ, c[1]); maxZ = Math.max(maxZ, c[1]); max = Math.max(max, value(c)); }
    const cols = maxX - minX + 1, rowsN = maxZ - minZ + 1;
    const size = Math.max(2, Math.min(28, Math.floor(Math.min(width / cols, 560 / rowsN))));
    const height = rowsN * size;
    const ratio = window.devicePixelRatio || 1;
    canvas.style.height = height + "px";
    canvas.width = width * ratio; canvas.height = height * ratio;
    const g = canvas.getContext("2d");
    g.setTransform(ratio, 0, 0, ratio, 0, 0);
    g.fillStyle = getComputedStyle(document.documentElement).getPropertyValue("--well");
    g.fillRect(0, 0, width, height);
    const offX = Math.max(0, (width - cols * size) / 2);
    cells = [];
    for (const c of chunks) {
      const f = Math.sqrt(value(c) / max); // sqrt: small chunks stay visible next to a very hot one
      const x = offX + (c[0] - minX) * size, y = (c[1] - minZ) * size;
      g.fillStyle = heatColor(f);
      g.fillRect(x, y, size - (size > 5 ? 1 : 0), size - (size > 5 ? 1 : 0));
      cells.push([x, y, size, c]);
    }
  };
  const at = (e) => {
    const rect = canvas.getBoundingClientRect();
    const px = e.clientX - rect.left, py = e.clientY - rect.top;
    return cells.find(([x, y, s]) => px >= x && px < x + s && py >= y && py < y + s);
  };
  canvas.addEventListener("mousemove", (e) => {
    const cell = at(e);
    if (!cell) { tip.hidden = true; return; }
    const [cx, cz, en, bn, et, bt] = cell[3];
    tip.innerHTML = `<b>Chunk ${cx}, ${cz}</b> <span class="muted">(blocos ${cx * 16}…${cx * 16 + 15}, ${cz * 16}…${cz * 16 + 15})</span>
      <div>Total: <b>${ms(perTick(t, en + bn))}</b> por tick</div>
      <div>Entidades: ${ms(perTick(t, en))} · ${fmt(et / t.sampledTicks, 1)} por tick</div>
      <div>Block entities: ${ms(perTick(t, bn))} · ${fmt(bt / t.sampledTicks, 1)} por tick</div><div class="muted">clique para copiar o tp</div>`;
    tip.hidden = false;
    tip.style.left = Math.min(innerWidth - tip.offsetWidth - 8, e.clientX + 14) + "px";
    tip.style.top = e.clientY + 14 + "px";
  });
  canvas.addEventListener("mouseleave", () => { tip.hidden = true; });
  canvas.addEventListener("click", async (e) => {
    const cell = at(e);
    if (!cell) return;
    const [cx, cz] = cell[3];
    const cmd = `/execute in ${worldKey(t.worlds[+select.value].name)} run tp @s ${cx * 16 + 8} ~ ${cz * 16 + 8}`;
    const info = document.getElementById("heat-info");
    try { await navigator.clipboard.writeText(cmd); info.textContent = "Copiado: " + cmd; } catch { info.textContent = cmd; }
  });
  select.addEventListener("change", draw);
  document.querySelectorAll("[data-heat]").forEach((b) => b.addEventListener("click", () => {
    document.querySelectorAll("[data-heat]").forEach((x) => x.classList.toggle("on", x === b));
    mode = b.dataset.heat;
    draw();
  }));
  draw();
}

function heatColor(f) {
  // lime (cheap) -> amber -> red (expensive), same hues as the rest of the viewer
  const stops = [[200, 240, 49], [245, 197, 66], [244, 122, 31], [255, 95, 99]];
  const p = Math.min(0.999, Math.max(0, f)) * (stops.length - 1);
  const i = Math.floor(p), k = p - i, a = stops[i], b = stops[i + 1];
  return `rgb(${a.map((v, j) => Math.round(v + (b[j] - v) * k)).join(",")})`;
}
