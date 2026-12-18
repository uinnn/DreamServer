// World map: the real terrain (map item colours) with the cost of every chunk painted on top.
import { esc, fmt, ms, ns, css, short, bar, segments, tpCommand, copyButton, pct, empty } from "./util.js";
import { showTip, hideTip } from "./charts.js";

const key = (x, z) => x + "," + z;

function heatColor(f) { // lime (cheap) -> amber -> red (expensive)
  const stops = [[200, 240, 49], [245, 197, 66], [244, 122, 31], [235, 40, 50]];
  const p = Math.min(0.999, Math.max(0, f)) * (stops.length - 1), i = Math.floor(p), k = p - i, a = stops[i], b = stops[i + 1];
  return a.map((v, j) => Math.round(v + (b[j] - v) * k)).join(",");
}

/** Every chunk drawn once into one big image, 16×16 pixels each. */
function atlas(terrain, chunks) {
  const cols = 64, canvas = document.createElement("canvas");
  canvas.width = cols * 16; canvas.height = Math.max(1, Math.ceil(chunks.length / cols)) * 16;
  const g = canvas.getContext("2d"), tile = g.createImageData(16, 16), where = new Map();
  chunks.forEach(([x, z, data], i) => {
    const raw = atob(data);
    for (let k = 0; k < 256; k++) {
      const id = raw.charCodeAt(k), c = terrain.palette[id];
      tile.data[k * 4] = c >> 16; tile.data[k * 4 + 1] = (c >> 8) & 255; tile.data[k * 4 + 2] = c & 255;
      tile.data[k * 4 + 3] = id < 4 ? 0 : 255; // nothing there (void)
    }
    const ax = (i % cols) * 16, ay = Math.floor(i / cols) * 16;
    g.putImageData(tile, ax, ay);
    where.set(key(x, z), [ax, ay]);
  });
  return { canvas, where };
}

export function renderMap(el, r) {
  const t = r.timings;
  if (!t?.worlds.length) { el.innerHTML = empty("Este relatório não tem medição por chunk."); return; }
  const base = Math.max(0.001, r.ticks.avg / 1000);
  const perTick = (n) => n / 1e6 / Math.max(1, t.sampledTicks);
  el.innerHTML = `<div class="map-layout">
    <div class="card map-card">
      <div class="map-tools"><select id="m-world" aria-label="Mundo">${t.worlds.map((w, i) => `<option value="${i}">${esc(w.name)}</option>`).join("")}</select><div id="m-mode"></div>
        <label class="small">Calor <input type="range" id="m-heat" min="0" max="100" value="60" aria-label="Intensidade do calor"></label>
        <label class="small"><input type="checkbox" id="m-points" checked> entidades e blocos caros</label><label class="small"><input type="checkbox" id="m-players" checked> jogadores</label></div>
      <div class="map-box"><canvas id="m-canvas" tabindex="0" aria-label="Mapa do mundo com o custo de cada chunk. Arraste para mover, use a roda ou os botões para o zoom."></canvas>
        <div class="map-zoom"><button class="btn" data-z="1.5" type="button" aria-label="Aproximar">+</button><button class="btn" data-z="0.667" type="button" aria-label="Afastar">−</button><button class="btn" id="m-fit" type="button" title="Mostrar tudo" aria-label="Mostrar tudo">⤢</button></div>
        <div class="map-pos mono small" id="m-pos"></div></div>
      <div class="heat-legend"><span>barato</span><i></i><span id="m-max"></span><span class="grow"></span><span>Arraste para mover, role para aproximar, clique num chunk para ver o que tem nele.</span></div>
    </div>
    <aside><div class="card" id="m-side"></div><div class="card"><h2>Chunks mais caros</h2><div id="m-rank"></div></div></aside></div>`;
  const $ = (id) => el.querySelector("#" + id), canvas = $("m-canvas"), g = canvas.getContext("2d");
  let world, chunks, max, image, view = { x: 0, z: 0, s: 2 }, mode = "all", picked = null, frame = 0; // view: block at the centre, pixels per block
  const value = (c) => (!c ? 0 : mode === "entity" ? c[2] : mode === "block" ? c[3] : c[2] + c[3]);
  const players = () => (t.network?.players || []).filter((p) => p.name && p.world === world.name);

  function load() {
    world = t.worlds[+$("m-world").value];
    chunks = new Map(world.chunks.map((c) => [key(c[0], c[1]), c]));
    const terrain = r.terrain?.worlds.find((w) => w.name === world.name);
    image = terrain?.chunks.length ? atlas(r.terrain, terrain.chunks) : null;
    world.fresh = new Set((world.newChunks || []).map(([x, z]) => key(x, z)));
    picked = null;
    measure();
    const hot = ranking()[0];
    view = hot ? { x: hot[0] * 16 + 8, z: hot[1] * 16 + 8, s: 2.2 } : { x: 0, z: 0, s: 2 };
    if (hot) pick(hot[0], hot[1]); else side();
    rank(); draw();
  }
  const ranking = () => [...world.chunks].filter((c) => value(c) > 0).sort((a, b) => value(b) - value(a));
  function measure() { max = world.chunks.reduce((a, c) => Math.max(a, value(c)), 0); $("m-max").textContent = `caro (${ms(perTick(max))} por tick)`; }

  function draw() {
    cancelAnimationFrame(frame);
    frame = requestAnimationFrame(() => {
      const W = canvas.clientWidth, H = canvas.clientHeight, ratio = devicePixelRatio || 1;
      if (!W) return;
      if (canvas.width !== Math.round(W * ratio) || canvas.height !== Math.round(H * ratio)) { canvas.width = Math.round(W * ratio); canvas.height = Math.round(H * ratio); }
      g.setTransform(ratio, 0, 0, ratio, 0, 0);
      g.imageSmoothingEnabled = false;
      g.fillStyle = css("--well"); g.fillRect(0, 0, W, H);
      const size = view.s * 16, px = (b) => W / 2 + (b - view.x) * view.s, pz = (b) => H / 2 + (b - view.z) * view.s;
      const cx0 = Math.floor((view.x - W / 2 / view.s) / 16), cx1 = Math.floor((view.x + W / 2 / view.s) / 16), cz0 = Math.floor((view.z - H / 2 / view.s) / 16), cz1 = Math.floor((view.z + H / 2 / view.s) / 16);
      const inside = (k) => { const [x, z] = k.split(",").map(Number); return x >= cx0 && x <= cx1 && z >= cz0 && z <= cz1 ? [x, z] : null; };
      const cell = (x, z) => { const a = Math.round(px(x * 16)), b = Math.round(pz(z * 16)); return [a, b, Math.round(px(x * 16 + 16)) - a, Math.round(pz(z * 16 + 16)) - b]; };
      if (image) for (const [k, [ax, ay]] of image.where) { const c = inside(k); if (c) g.drawImage(image.canvas, ax, ay, 16, 16, ...cell(...c)); }
      const strength = +$("m-heat").value / 100;
      if (mode === "new") { g.fillStyle = `rgba(74,107,255,${strength})`; for (const k of world.fresh) { const c = inside(k); if (c) g.fillRect(...cell(...c)); } }
      else if (strength) for (const [k, c] of chunks) {
        const v = value(c), at = v > 0 && inside(k);
        if (!at) continue;
        const f = Math.sqrt(v / max); // square root: ordinary chunks stay visible next to a very hot one
        g.fillStyle = `rgba(${heatColor(f)},${strength * (0.25 + 0.75 * f)})`;
        g.fillRect(...cell(...at));
      }
      if (size >= 22) { // chunk borders
        g.strokeStyle = "rgba(0,0,0,.28)"; g.lineWidth = 1; g.beginPath();
        for (let x = cx0; x <= cx1 + 1; x++) { const a = Math.round(px(x * 16)) + 0.5; g.moveTo(a, 0); g.lineTo(a, H); }
        for (let z = cz0; z <= cz1 + 1; z++) { const a = Math.round(pz(z * 16)) + 0.5; g.moveTo(0, a); g.lineTo(W, a); }
        g.stroke();
      }
      const dot = (x, z, radius, fill) => { g.beginPath(); g.arc(px(x + 0.5), pz(z + 0.5), radius, 0, 7); g.fillStyle = fill; g.fill(); g.lineWidth = 1.5; g.strokeStyle = "#0b0b0c"; g.stroke(); };
      if ($("m-points").checked && view.s >= 1) {
        for (const b of world.blocks.slice(0, 80)) dot(b[1], b[3], 3, "#4ad0ff");
        for (const e of world.entities.slice(0, 80)) dot(e[2], e[4], 3, "#ffffff");
      }
      if ($("m-players").checked) for (const p of players()) {
        dot(p.x, p.z, 5, "#c8f031");
        g.font = "600 12px sans-serif"; g.lineWidth = 3; g.strokeStyle = "#0b0b0c"; g.strokeText(p.name, px(p.x) + 9, pz(p.z) + 4); g.fillStyle = "#fff"; g.fillText(p.name, px(p.x) + 9, pz(p.z) + 4);
      }
      if (picked) { const [a, b, w, h] = cell(...picked); g.lineWidth = 4; g.strokeStyle = "#0b0b0c"; g.strokeRect(a, b, w, h); g.lineWidth = 2; g.strokeStyle = "#fff"; g.strokeRect(a, b, w, h); }
    });
  }

  function pick(x, z) { picked = [x, z]; side(); draw(); }
  function side() {
    const box = $("m-side");
    if (!picked) { box.innerHTML = `<h2>Chunk</h2>${empty("Clique num chunk do mapa.")}`; return; }
    const [x, z] = picked, c = chunks.get(key(x, z)), in16 = (a, b) => Math.floor(a / 16) === x && Math.floor(b / 16) === z;
    const head = `<h2>Chunk ${x}, ${z}<small>${copyButton(tpCommand(world.name, x * 16 + 8, "~", z * 16 + 8))}</small></h2><p class="muted small">Blocos ${x * 16} a ${x * 16 + 15}, ${z * 16} a ${z * 16 + 15}${world.fresh.has(key(x, z)) ? " · gerado durante a gravação" : ""}${image && !image.where.has(key(x, z)) ? " · já tinha sido descarregado no fim, por isso aparece sem terreno" : ""}</p>`;
    if (!c) { box.innerHTML = head + empty("Nada gastou tempo aqui."); return; }
    const total = c[2] + c[3], things = [...world.entities.filter((e) => in16(e[2], e[4])).map((e) => [e[0], e[2], e[3], e[4], e[5]]), ...world.blocks.filter((b) => in16(b[1], b[3])).map((b) => [b[0], b[1], b[2] + 1, b[3], b[4]])].sort((a, b) => b[4] - a[4]).slice(0, 8);
    box.innerHTML = `${head}<div class="big-number">${ms(perTick(total))}<small>por tick · ${pct(perTick(total) / base)} do tick</small></div>
      ${c[6]?.length ? `<h3>O que pesa aqui</h3>${c[6].map(([type, nanos, calls]) => `<div class="part"><span>${esc(short(type))} <small class="muted">× ${fmt(calls / t.sampledTicks, calls / t.sampledTicks < 10 ? 1 : 0)}</small></span>${bar(nanos / total)}<b>${ms(perTick(nanos))}</b></div>`).join("")}`
        : `<p>Entidades: <b>${ms(perTick(c[2]))}</b> · blocos: <b>${ms(perTick(c[3]))}</b></p>`}
      ${things.length ? `<h3>Os piores daqui</h3>${things.map(([type, a, b, d, nanos]) => `<div class="part"><span>${esc(short(type))} <small class="mono muted">${a} ${b} ${d}</small></span><b>${ns(nanos / t.sampledTicks)}</b>${copyButton(tpCommand(world.name, a, b, d), "tp")}</div>`).join("")}` : ""}`;
  }
  function rank() {
    const list = mode === "new" ? [] : ranking().slice(0, 12);
    $("m-rank").innerHTML = list.length ? list.map((c, i) => `<button class="rank" type="button" data-x="${c[0]}" data-z="${c[1]}"><em>${i + 1}</em><span>${c[0]}, ${c[1]} <small class="muted">${esc(c[6]?.[0] ? short(c[6][0][0]) : "")}</small></span>${bar(value(c) / max)}<b>${ms(perTick(value(c)))}</b></button>`).join("")
      : mode === "new" ? `<p class="muted">${fmt(t.newChunkCount?.[world.name] || 0, 0)} chunks novos foram gerados neste mundo durante a gravação, pintados de azul.</p>` : empty("Nada medido.");
    $("m-rank").querySelectorAll("button").forEach((b) => b.addEventListener("click", () => { view.x = +b.dataset.x * 16 + 8; view.z = +b.dataset.z * 16 + 8; view.s = Math.max(view.s, 3); pick(+b.dataset.x, +b.dataset.z); }));
  }

  const blockAt = (e) => { const q = canvas.getBoundingClientRect(); return [view.x + (e.clientX - q.left - q.width / 2) / view.s, view.z + (e.clientY - q.top - q.height / 2) / view.s]; };
  function zoom(f, e) {
    const s = Math.min(24, Math.max(0.05, view.s * f));
    if (e) { const [bx, bz] = blockAt(e); view.x = bx - ((bx - view.x) * view.s) / s; view.z = bz - ((bz - view.z) * view.s) / s; }
    view.s = s; draw();
  }
  const pointers = new Map();
  let moved = 0, pinch = 0;
  canvas.addEventListener("pointerdown", (e) => { canvas.setPointerCapture(e.pointerId); pointers.set(e.pointerId, e); moved = 0; pinch = 0; });
  canvas.addEventListener("pointermove", (e) => {
    const [bx, bz] = blockAt(e), x = Math.floor(bx / 16), z = Math.floor(bz / 16);
    $("m-pos").textContent = `${Math.floor(bx)}, ${Math.floor(bz)}`;
    const last = pointers.get(e.pointerId);
    if (last) {
      pointers.set(e.pointerId, e);
      if (pointers.size === 2) { const [a, b] = [...pointers.values()], d = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY); if (pinch) zoom(d / pinch, { clientX: (a.clientX + b.clientX) / 2, clientY: (a.clientY + b.clientY) / 2 }); pinch = d; moved = 99; return; }
      const dx = e.clientX - last.clientX, dz = e.clientY - last.clientY;
      moved += Math.abs(dx) + Math.abs(dz); view.x -= dx / view.s; view.z -= dz / view.s;
      hideTip(); draw(); return;
    }
    const c = chunks.get(key(x, z));
    showTip(e, `<b>Chunk ${x}, ${z}</b>${c ? `<div>${ms(perTick(c[2] + c[3]))} por tick</div>${(c[6] || []).slice(0, 3).map(([type, n]) => `<div class="muted">${esc(short(type))}: ${ms(perTick(n))}</div>`).join("")}` : `<div class="muted">sem custo medido</div>`}`);
  });
  const up = (e) => { if (pointers.delete(e.pointerId) && e.type === "pointerup" && moved < 6) { const [bx, bz] = blockAt(e); pick(Math.floor(bx / 16), Math.floor(bz / 16)); } pinch = 0; };
  canvas.addEventListener("pointerup", up); canvas.addEventListener("pointercancel", up); canvas.addEventListener("pointerleave", hideTip);
  canvas.addEventListener("wheel", (e) => { e.preventDefault(); zoom(e.deltaY < 0 ? 1.2 : 1 / 1.2, e); }, { passive: false });
  canvas.addEventListener("keydown", (e) => {
    const step = 64 / view.s, go = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] }[e.key];
    if (go) { view.x += go[0]; view.z += go[1]; } else if (e.key === "+" || e.key === "=") view.s *= 1.3; else if (e.key === "-") view.s /= 1.3; else return;
    e.preventDefault(); draw();
  });
  el.querySelectorAll("[data-z]").forEach((b) => b.addEventListener("click", () => zoom(+b.dataset.z)));
  $("m-fit").addEventListener("click", () => {
    const all = [...(image ? image.where.keys() : chunks.keys())].map((k) => k.split(",").map(Number));
    if (!all.length) return;
    const [x0, x1, z0, z1] = all.reduce(([a, b, c, d], [x, z]) => [Math.min(a, x), Math.max(b, x), Math.min(c, z), Math.max(d, z)], [Infinity, -Infinity, Infinity, -Infinity]);
    view = { x: (x0 + x1 + 1) * 8, z: (z0 + z1 + 1) * 8, s: Math.max(0.05, Math.min(6, 0.95 * Math.min(canvas.clientWidth / ((x1 - x0 + 1) * 16), canvas.clientHeight / ((z1 - z0 + 1) * 16)))) };
    draw();
  });
  segments($("m-mode"), [["all", "Tudo"], ["entity", "Entidades"], ["block", "Blocos"], ["new", "Chunks novos"]], mode, (v) => { mode = v; measure(); rank(); draw(); });
  $("m-world").addEventListener("change", load);
  for (const id of ["m-heat", "m-points", "m-players"]) $(id).addEventListener("input", draw);
  load();
}
