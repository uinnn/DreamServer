// The panel at the side that explains a method or a subject in plain words. It stays open while other things are clicked.
import { esc, pct, pill, copyButton, splitFrame } from "./util.js";
import { describe, methodFacts } from "./explain.js";
import { suggestions, bindSuggestions } from "./tuning.js";

const panel = document.createElement("aside");
panel.id = "explain";
panel.hidden = true;
panel.setAttribute("aria-label", "Explicação");
document.body.append(panel);
let back = null; // what had the focus before opening

const share = (v) => pct(v, v < 0.01 ? 2 : 1);
const plain = (name) => (/(^|\.)0x/.test(name) ? "função interna (lambda)" : splitFrame(name)[1]);

export function closeExplain() {
  if (panel.hidden) return;
  panel.hidden = true;
  if (back?.isConnected) back.focus?.({ preventScroll: true });
  back = null;
}
document.addEventListener("keydown", (e) => { if (e.key === "Escape") closeExplain(); });

/** Opens the panel with any content. */
export function show(title, kind, body) {
  if (panel.hidden) back = document.activeElement;
  panel.innerHTML = `<header><div><div class="muted small">${esc(kind)}</div><h2>${esc(title)}</h2></div><button class="btn tiny" type="button" data-close>Fechar</button></header>${body}`;
  panel.hidden = false;
  panel.scrollTop = 0;
  panel.querySelector("[data-close]").addEventListener("click", closeExplain);
  panel.querySelector("[data-close]").focus({ preventScroll: true });
  bindSuggestions(panel);
}
const reduce = (subject) => `<h3>Como reduzir</h3><p>${esc(subject.reduce)}</p>${suggestions(subject.apply)}`;

export function explainMethod(report, thread, frame) {
  const m = methodFacts(report, thread, frame), caller = (f) => (f ? plain(report.frames[f]) : "início da thread");
  show(plain(m.name), "Método", `<p class="mono muted">${esc(m.name)}</p>${m.owner.plugin ? pill(`plugin ${m.owner.name}`, "warn") : pill(m.owner.name)} ${copyButton(m.name, "copiar nome")}
    <div class="nums"><div><b>${share(m.total / m.all)}</b><span class="muted small">com tudo o que ele chama</span></div><div><b>${share(m.self / m.all)}</b><span class="muted small">só ele mesmo</span></div></div>
    <h3>O que faz</h3><p>${esc(describe(m.name, m.owner))}</p>
    <h3>Faz parte de</h3><p><b>${esc(m.subject.name)}</b>. ${esc(m.subject.what)}</p>
    <h3>Quem chama</h3>${m.callers.map(([f, v]) => `<button type="button" class="who" data-frame="${f}" ${f ? "" : "disabled"}><span class="mono" title="${esc(report.frames[f] || "")}">${esc(caller(f))}</span><b class="num">${share(v / m.all)}</b></button>`).join("")}
    ${m.plugins.length ? `<h3>Plugins que pediram isto</h3>${m.plugins.map(([name, v]) => `<div class="who"><span>${esc(name)}</span><b class="num">${share(v / m.all)}</b></div>`).join("")}` : ""}${reduce(m.subject)}`);
  panel.querySelectorAll("[data-frame]").forEach((b) => b.addEventListener("click", () => explainMethod(report, thread, +b.dataset.frame)));
}

/** s: one subject of bySubject(). */
export function explainSubject(report, thread, s) {
  const all = thread.base || thread.total[0] || 1, top = [...s.methods].sort((a, b) => b[1] - a[1]).slice(0, 6);
  show(s.subject.name, "Assunto", `<div class="nums"><div><b>${share(s.value / all)}</b><span class="muted small">da thread</span></div></div>
    <h3>O que é</h3><p>${esc(s.subject.what)}</p>${reduce(s.subject)}
    <h3>Métodos que mais pesam aqui</h3>${top.map(([f, v]) => `<button type="button" class="who" data-frame="${f}"><span class="mono" title="${esc(report.frames[f])}">${esc(plain(report.frames[f]))}</span><b class="num">${share(v / all)}</b></button>`).join("")}`);
  panel.querySelectorAll("[data-frame]").forEach((b) => b.addEventListener("click", () => explainMethod(report, thread, +b.dataset.frame)));
}
