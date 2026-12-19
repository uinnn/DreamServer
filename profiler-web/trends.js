// Trends over the minute history: pure functions (no page access), so they can be tested with made-up data.
// A minute: { t (ms), seconds, tps, tpsMin, mspt, msptMax, slowTicks, heapAvg, heapMin, heapMax, cpu, players, entities, chunks }

const HOUR = 3600e3, DAY = 24 * HOUR;

export function parseMinutes(text) {
  const lines = text.split(/\r?\n/);
  const names = lines[0].split(",");
  const out = [];
  for (const line of lines.slice(1)) {
    const parts = line.split(",");
    if (parts.length > names.length || parts.length < 14) continue; // blank, or cut by a crash; old lines have fewer columns
    const m = {};
    let ok = true;
    names.forEach((n, i) => { if (i >= parts.length) { m[n] = null; return; } m[n] = Number(parts[i]); if (parts[i] === "" || !Number.isFinite(m[n])) ok = false; });
    if (!ok) continue;
    m.t = m.minute * 60000;
    out.push(m);
  }
  return out.sort((a, b) => a.t - b.t);
}

export function parseEvents(text) {
  const out = [];
  for (const line of text.split(/\r?\n/)) {
    if (!line.trim()) continue;
    try { const e = JSON.parse(line); if (Number.isFinite(e.t) && e.kind) out.push(e); } catch { /* cut by a crash */ }
  }
  return out.sort((a, b) => a.t - b.t);
}

const mean = (a) => (a.length ? a.reduce((x, y) => x + y, 0) / a.length : 0);
export function median(a) {
  if (!a.length) return 0;
  const s = [...a].sort((x, y) => x - y), i = s.length >> 1;
  return s.length % 2 ? s[i] : (s[i - 1] + s[i]) / 2;
}
const num = (v, d = 1) => Number(v).toLocaleString("pt-BR", { maximumFractionDigits: d });
/** A minute that players noticed: TPS fell, or several ticks were slow. */
export const isLag = (m) => m.tps < 18 || m.slowTicks >= 20;

/** Stretches between restarts, so memory of one run is never compared with another. */
export function runs(minutes, events) {
  const cuts = events.filter((e) => e.kind === "start").map((e) => e.t);
  const out = [];
  let current = [], next = 0;
  for (const m of minutes) {
    let cut = false;
    while (next < cuts.length && cuts[next] < m.t + 60000) { cut = true; next++; }
    if (cut && current.length) { out.push(current); current = []; }
    current.push(m);
  }
  if (current.length) out.push(current);
  return out;
}

/** Straight line through points; r2 says how well it fits (1 = perfectly). */
function fit(xs, ys) {
  const mx = mean(xs), my = mean(ys);
  let sxy = 0, sxx = 0, syy = 0;
  xs.forEach((x, i) => { sxy += (x - mx) * (ys[i] - my); sxx += (x - mx) ** 2; syy += (ys[i] - my) ** 2; });
  return { slope: sxx ? sxy / sxx : 0, r2: sxx && syy ? (sxy * sxy) / (sxx * syy) : 0 };
}

/**
 * MSPT of two stretches compared only at the same number of players, so a fuller server does not look like a slower
 * one. Returns null when they never had the same player count for long enough.
 */
export function compareAtSamePlayers(before, after, least = 30) {
  const group = (list) => {
    const g = new Map();
    for (const m of list) { const k = m.players < 5 ? m.players : Math.round(m.players / 5) * 5; if (!g.has(k)) g.set(k, []); g.get(k).push(m.mspt); }
    return g;
  };
  const a = group(before), b = group(after);
  let weight = 0, va = 0, vb = 0;
  for (const [players, x] of a) {
    const y = b.get(players);
    if (!y || x.length < 10 || y.length < 10) continue;
    const w = Math.min(x.length, y.length);
    weight += w; va += median(x) * w; vb += median(y) * w;
  }
  if (weight < least || !va) return null;
  return { before: va / weight, after: vb / weight, change: vb / va - 1, minutes: weight };
}

export function describeEvent(e) {
  const list = (a) => (a || []).join(", ");
  switch (e.kind) {
    case "start": return "Servidor iniciado";
    case "stop": return "Servidor desligado";
    case "off": return "Histórico desligado";
    case "crash": return "O servidor caiu ou foi encerrado à força";
    case "version": return `Versão do servidor: ${e.from} → ${e.to}`;
    case "java": return `Java: ${e.from} → ${e.to}`;
    case "lag": return e.cause === "freeze" ? `Servidor congelado por ${num(e.value / 1000, 0)} s` : e.cause === "spike" ? `Pico de ${num(e.value, 0)} ms` : `TPS em ${num(e.value)}`;
    case "plugins": return [["Plugins novos", e.added], ["removidos", e.removed], ["atualizados", e.updated]].filter(([, a]) => a && a.length).map(([n, a]) => `${n}: ${list(a)}`).join("; ");
    case "settings": return [e.to ? `Template: ${e.from} → ${e.to}` : "", e.total ? `Configuração: ${list(e.changes)}${e.total > e.changes.length ? ` e mais ${e.total - e.changes.length}` : ""}` : ""].filter(Boolean).join("; ");
    default: return e.kind;
  }
}

/** Findings like the ones of a report: { level, title, evidence, fix }. All text is plain (escape before showing). */
export function trends(minutes, events, now = Date.now()) {
  const out = [];
  if (!minutes.length) return out;

  // ---- memory that only grows: lowest heap of each hour (what is left after the GC), inside one run
  const last = runs(minutes, events).pop();
  const hours = new Map();
  for (const m of last) { const h = Math.floor(m.t / HOUR); hours.set(h, Math.min(hours.get(h) ?? Infinity, m.heapMin)); }
  const floor = [...hours.entries()].slice(1); // the first hour is still filling up
  if (floor.length >= 6) {
    const { slope, r2 } = fit(floor.map(([h]) => h), floor.map(([, v]) => v));
    const grown = slope * (floor[floor.length - 1][0] - floor[0][0]);
    const max = last[last.length - 1].heapMax;
    if (slope > 0 && r2 > 0.7 && grown > max * 0.15) {
      const left = Math.max(0, (max - floor[floor.length - 1][1]) / slope);
      out.push({ level: left < 24 ? "bad" : "warn", title: "A memória só cresce: possível vazamento",
        evidence: `Depois de limpar o lixo, o mínimo de memória em uso subiu ${num(grown, 0)} MB em ${floor.length} horas (≈ ${num(slope, 0)} MB por hora). Nesse ritmo, o heap de ${num(max, 0)} MB enche em cerca de ${num(left, 0)} h.`,
        fix: "Pode ser um plugin que guarda dados e nunca solta, ou só mais chunks e jogadores: confira se eles também cresceram. Grave um relatório e, se continuar, remova plugins um a um; reiniciar só adia." });
    }
  }

  // ---- this week against the week before
  const week = minutes.filter((m) => m.t >= now - 7 * DAY), previous = minutes.filter((m) => m.t < now - 7 * DAY && m.t >= now - 14 * DAY);
  const days = (list) => new Set(list.map((m) => new Date(m.t).toDateString())).size;
  if (days(week) >= 3 && days(previous) >= 3) {
    const c = compareAtSamePlayers(previous, week, 300);
    if (c && c.change > 0.2 && c.after - c.before > 2) out.push({ level: c.after > 35 ? "bad" : "warn", title: `O servidor ficou ${num(c.change * 100, 0)}% mais pesado em uma semana`,
      evidence: `MSPT de ${num(c.before)} para ${num(c.after)} ms com o mesmo número de jogadores.`, fix: "Veja nos eventos abaixo o que mudou no período. Farms e mobs acumulados também causam isso: compare um relatório de hoje com um antigo." });
    else if (c && c.change < -0.2 && c.before - c.after > 2) out.push({ level: "good", title: `O servidor ficou ${num(-c.change * 100, 0)}% mais leve em uma semana`, evidence: `MSPT de ${num(c.before)} para ${num(c.after)} ms com o mesmo número de jogadores.`, fix: "" });
  }

  // ---- lag at the same hour of the day
  const byHour = Array.from({ length: 24 }, () => ({ seen: new Set(), lag: new Set() }));
  const lagPerHour = new Map();
  for (const m of minutes) {
    const d = new Date(m.t), day = d.toDateString(), h = d.getHours();
    byHour[h].seen.add(day);
    if (isLag(m)) lagPerHour.set(day + h, (lagPerHour.get(day + h) || 0) + 1);
    if ((lagPerHour.get(day + h) || 0) >= 3) byHour[h].lag.add(day);
  }
  const share = (h) => (h.seen.size ? h.lag.size / h.seen.size : 0);
  const usual = mean(byHour.filter((h) => h.seen.size >= 3).map(share));
  const fixed = byHour.map((h, i) => [i, h]).filter(([, h]) => h.lag.size >= 3 && share(h) >= 0.6 && share(h) >= usual * 2);
  if (fixed.length && fixed.length <= 8) {
    out.push({ level: "warn", title: `O lag se repete no mesmo horário: ${fixed.map(([i]) => i + "h").join(", ")}`,
      evidence: fixed.map(([i, h]) => `${i}h: lag em ${h.lag.size} de ${h.seen.size} dias`).join("; ") + `. Nos outros horários é bem mais raro.`,
      fix: "Se for o horário de mais jogadores, é carga. Se não, procure algo agendado: backup, limpeza de mapa, salvamento de plugin ou tarefa da máquina." });
  }

  // ---- what changed when a plugin, setting or version changed
  const changes = events.filter((e) => ["plugins", "settings", "version", "java"].includes(e.kind));
  const groups = [];
  for (const e of changes) { // changes made together cannot be told apart
    const g = groups[groups.length - 1];
    if (g && e.t - g[g.length - 1].t < 5 * 60000) g.push(e); else groups.push([e]);
  }
  groups.forEach((g, i) => {
    const start = g[0].t, end = g[g.length - 1].t;
    const from = Math.max(start - 2 * DAY, i ? groups[i - 1][groups[i - 1].length - 1].t : 0), to = Math.min(end + 2 * DAY, i + 1 < groups.length ? groups[i + 1][0].t : Infinity);
    const before = minutes.filter((m) => m.t >= from && m.t < start - 60000), after = minutes.filter((m) => m.t > end + 10 * 60000 && m.t < to); // 10 min to warm up
    const c = compareAtSamePlayers(before, after, 60);
    if (!c || Math.abs(c.change) < 0.2 || Math.abs(c.after - c.before) < 2) return;
    const worse = c.change > 0;
    out.push({ level: worse ? (c.after > 35 ? "bad" : "warn") : "good", t: start,
      title: `${worse ? "Piorou" : "Melhorou"} ${num(Math.abs(c.change) * 100, 0)}% depois de uma mudança em ${new Date(start).toLocaleString("pt-BR", { dateStyle: "short", timeStyle: "short" })}`,
      evidence: `${g.map(describeEvent).join("; ")}. MSPT de ${num(c.before)} para ${num(c.after)} ms com o mesmo número de jogadores.`,
      fix: worse ? "A coincidência não prova a causa. Desfaça a mudança por um dia e veja se o MSPT volta." : "" });
  });

  // ---- crashes
  const crashes = events.filter((e) => e.kind === "crash" && e.t >= now - 7 * DAY);
  if (crashes.length) out.push({ level: crashes.length >= 3 ? "bad" : "warn", title: crashes.length === 1 ? "O servidor caiu uma vez nos últimos 7 dias" : `O servidor caiu ${crashes.length} vezes nos últimos 7 dias`,
    evidence: crashes.slice(-5).map((e) => new Date(e.t).toLocaleString("pt-BR", { dateStyle: "short", timeStyle: "short" })).join(", ") + ". Conta toda vez que ele não foi desligado pelo comando stop, inclusive fechar a janela ou faltar luz.",
    fix: "Veja a pasta crash-reports e o fim do log anterior ao horário da queda." });

  const order = { bad: 0, warn: 1, info: 2, good: 3 };
  return out.sort((a, b) => order[a.level] - order[b.level]);
}
