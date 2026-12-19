// Goals, results of setting tests, capacity and the weekly summary: pure functions (no page access), so they can be
// tested with made-up data. Minutes are those of trends.js.
import { isLag, median, compareAtSamePlayers, describeEvent } from "./trends.js";

const DAY = 86400e3;
const mean = (a) => (a.length ? a.reduce((x, y) => x + y, 0) / a.length : 0);
const quantile = (a, q) => { if (!a.length) return 0; const s = [...a].sort((x, y) => x - y); return s[Math.min(s.length - 1, Math.max(0, Math.ceil(q * s.length) - 1))]; };
const weighted = (list, key) => { const w = list.reduce((a, m) => a + m.seconds, 0) || 1; return list.reduce((a, m) => a + m[key] * m.seconds, 0) / w; };

// ---------------------------------------------------------------- goals
/** metric -> { name, unit, more (higher is better), suggest, hint, of(minutes, events, days) , report(r) }; null = not known */
export const METRICS = {
  tps: { name: "TPS médio de pelo menos", unit: "", more: true, suggest: 19.8, digits: 2, of: (m) => weighted(m, "tps"), report: (r) => mean(r.seconds.rows.map((x) => x[1])) },
  mspt: { name: "Tempo médio do tick até", unit: "ms", suggest: 30, digits: 1, of: (m) => weighted(m, "mspt"), report: (r) => r.ticks.avg / 1000 },
  p99: { name: "99% dos ticks abaixo de", unit: "ms", suggest: 40, digits: 1, hint: "vale se 95% dos minutos cumprirem", of: (m) => { const v = m.filter((x) => x.p99 != null).map((x) => x.p99); return v.length ? quantile(v, 0.95) : null; }, report: (r) => r.ticks.percentiles.p99 / 1000 },
  lag: { name: "Minutos com lag por dia, até", unit: "min", suggest: 5, digits: 1, hint: "TPS abaixo de 18 ou 20 ou mais ticks lentos", of: (m, e, days) => m.filter(isLag).length / Math.max(1 / 24, Math.min(days, m.reduce((a, x) => a + x.seconds, 0) / 86400)) },
  slow: { name: "Ticks acima de 50 ms por hora, até", unit: "", suggest: 10, digits: 1, of: (m) => m.reduce((a, x) => a + x.slowTicks, 0) / Math.max(1 / 60, m.reduce((a, x) => a + x.seconds, 0) / 3600), report: (r) => r.ticks.spikes.length / Math.max(1 / 60, r.meta.durationMs / 3600e3) },
  memory: { name: "Memória ocupada depois do GC, até", unit: "%", suggest: 70, digits: 0, of: (m) => mean(m.map((x) => (x.heapMin / Math.max(1, x.heapMax)) * 100)) },
  crashes: { name: "Quedas, até", unit: "", suggest: 0, digits: 0, hint: "inclui fechar a janela sem usar stop", of: (m, e) => e.filter((x) => x.kind === "crash").length },
};
const judged = (goal, value) => { const metric = METRICS[goal.metric]; return { ...goal, value, ok: value == null ? null : metric.more ? value >= goal.target : value <= goal.target }; };
/** Goals against the history of the last days. */
export function checkGoals(goals, minutes, events, now = Date.now(), days = 7) {
  const m = minutes.filter((x) => x.t >= now - days * DAY), e = events.filter((x) => x.t >= now - days * DAY);
  return goals.filter((g) => METRICS[g.metric]).map((g) => judged(g, m.length ? METRICS[g.metric].of(m, e, days) : null));
}
/** Goals against one recording; those that need days are left out. */
export const checkReport = (goals, r) => goals.filter((g) => METRICS[g.metric]?.report).map((g) => judged(g, METRICS[g.metric].report(r)));

// ---------------------------------------------------------------- tests of one setting
/**
 * Off, on, on, off. Ticks one after the other resemble each other, so the error comes from averages of 10 seconds.
 * verdict: better | worse | same (no clear difference) | short (not enough data).
 */
export function analyzeTest(test) {
  const blocks = (on) => test.phases.filter((p) => p.on === on).flatMap((p) => { const out = []; for (let i = 0; i + 5 <= p.seconds.length; i += 10) out.push(mean(p.seconds.slice(i, i + 10))); return out; });
  const off = blocks(false), on = blocks(true), before = mean(off), after = mean(on), spread = (a) => a.reduce((s, v) => s + (v - mean(a)) ** 2, 0) / Math.max(1, a.length - 1) / Math.max(1, a.length);
  const error = Math.sqrt(spread(off) + spread(on)), diff = after - before, change = before ? diff / before : 0, side = (key, want) => mean(test.phases.filter((p) => p.on === want).map((p) => p[key]));
  const load = ["players", "entities"].filter((k) => Math.abs(side(k, true) - side(k, false)) > Math.max(1, 0.1 * side(k, false)));
  const verdict = off.length < 2 || on.length < 2 ? "short" : Math.abs(diff) > 2 * error && Math.abs(change) >= 0.03 ? (diff < 0 ? "better" : "worse") : "same";
  return { before, after, diff, change, error, verdict, load };
}

// ---------------------------------------------------------------- how many players fit
/**
 * Straight line of tick time by players, from minutes with the same player count. Returns null when the player count
 * hardly changed. busy = how much heavier the worst 5% of the minutes are than the line.
 */
export function capacity(minutes) {
  const groups = new Map();
  for (const m of minutes) { if (!groups.has(m.players)) groups.set(m.players, []); groups.get(m.players).push(m); }
  const points = [...groups].filter(([, list]) => list.length >= 5).map(([players, list]) => ({ players, mspt: median(list.map((m) => m.mspt)), heap: median(list.map((m) => m.heapMin)), minutes: list.length })).sort((a, b) => a.players - b.players);
  if (points.length < 3 || points[points.length - 1].players - points[0].players < 3) return null;
  const line = (key) => {
    const w = points.map((p) => Math.min(60, p.minutes)), all = w.reduce((a, b) => a + b, 0), mx = points.reduce((a, p, i) => a + p.players * w[i], 0) / all, my = points.reduce((a, p, i) => a + p[key] * w[i], 0) / all;
    const sxx = points.reduce((a, p, i) => a + w[i] * (p.players - mx) ** 2, 0), slope = points.reduce((a, p, i) => a + w[i] * (p.players - mx) * (p[key] - my), 0) / sxx, base = my - slope * mx;
    const rest = points.reduce((a, p, i) => a + w[i] * (p[key] - base - slope * p.players) ** 2, 0), total = points.reduce((a, p, i) => a + w[i] * (p[key] - my) ** 2, 0);
    return { base, slope, error: Math.sqrt((rest / all) * (points.length / Math.max(1, points.length - 2)) / (sxx / all) / points.length), r2: total ? 1 - rest / total : 0 };
  };
  const mspt = line("mspt"), ratio = minutes.map((m) => m.mspt / Math.max(0.1, mspt.base + mspt.slope * m.players));
  return { points, mspt, heap: line("heap"), busy: Math.max(1, quantile(ratio, 0.95)), seen: points[points.length - 1].players, minutes: minutes.length };
}
/** Players at which the tick reaches a limit; Infinity when more players do not make it heavier. */
export const playersAt = (base, slope, limit, busy = 1) => (slope <= 0 ? Infinity : Math.max(0, Math.floor((limit / busy - base) / slope)));

// ---------------------------------------------------------------- week
export function week(minutes, events, tests, goals, now = Date.now()) {
  const cut = now - 7 * DAY, a = minutes.filter((m) => m.t >= cut), b = minutes.filter((m) => m.t < cut && m.t >= cut - 7 * DAY), ea = events.filter((e) => e.t >= cut), eb = events.filter((e) => e.t < cut && e.t >= cut - 7 * DAY);
  const facts = (m, e) => (m.length ? { hours: m.reduce((x, y) => x + y.seconds, 0) / 3600, tps: weighted(m, "tps"), mspt: weighted(m, "mspt"), p99: METRICS.p99.of(m), lag: m.filter(isLag).length, slow: METRICS.slow.of(m), worst: Math.max(...m.map((x) => x.msptMax)), players: Math.max(...m.map((x) => x.players)), average: weighted(m, "players"), entities: weighted(m, "entities"), crashes: e.filter((x) => x.kind === "crash").length } : null);
  const days = [];
  for (let i = 6; i >= 0; i--) {
    const start = new Date(now); start.setHours(0, 0, 0, 0); start.setDate(start.getDate() - i);
    const end = new Date(start); end.setDate(end.getDate() + 1);
    const list = minutes.filter((m) => m.t >= +start && m.t < +end);
    days.push({ t: +start, ...(facts(list, events.filter((e) => e.t >= +start && e.t < +end)) || { hours: 0 }) });
  }
  return { now: facts(a, ea), before: facts(b, eb), same: a.length && b.length ? compareAtSamePlayers(b, a, 60) : null, days,
    changes: ea.filter((e) => ["plugins", "settings", "version", "java"].includes(e.kind)).map((e) => ({ t: e.t, text: describeEvent(e) })),
    lags: ea.filter((e) => e.kind === "lag").sort((x, y) => (y.cause === "low-tps" ? 0 : y.value) - (x.cause === "low-tps" ? 0 : x.value)).slice(0, 5), lagCount: ea.filter((e) => e.kind === "lag").length,
    tests: tests.filter((t) => t.t >= cut), goals: checkGoals(goals, minutes, events, now) };
}
