// Bars that open: each bar shows what is inside it when clicked. All bars share one scale, so sizes can be compared.
import { esc, fmt, pct, css, empty } from "./util.js";

const STEP = 12; // bars shown at once inside one bar

/**
 * items: { label, sub?, value, color?, kids?: array or function, pick?: called on click of a bar without kids,
 * help?: called by the "?" button, action?: html after the value }. opt: total (for the percentages; default = sum),
 * format(value) (extra column), open (how many levels of the heaviest bar start open).
 */
export function openBars(el, items, { total, format = null, open = 1, none = "Nada medido nesta gravação." } = {}) {
  const roots = items.filter((i) => i.value > 0).sort((a, b) => b.value - a.value);
  if (!roots.length) { el.innerHTML = empty(none); return; }
  const all = total || roots.reduce((a, i) => a + i.value, 0), top = roots[0].value;
  const share = (v) => pct(v / all, v / all < 0.01 ? 2 : 1);
  el.innerHTML = "";
  el.classList.add("obars");
  el.classList.toggle("with-value", !!format);

  const level = (parent, list, depth, paint, openLevels) => {
    let shown = 0;
    const more = document.createElement("button");
    more.type = "button"; more.className = "btn tiny omore";
    const next = () => {
      more.remove();
      list.slice(shown, shown + STEP).forEach((i, k) => row(parent, i, depth, i.color || paint, shown === 0 && k === 0 ? openLevels : 0));
      shown += STEP;
      if (shown < list.length) { more.textContent = `mostrar mais ${fmt(Math.min(STEP, list.length - shown), 0)} de ${fmt(list.length - shown, 0)}`; more.style.marginLeft = `${depth * 18 + 22}px`; parent.append(more); }
    };
    more.addEventListener("click", next);
    next();
  };

  const row = (parent, i, depth, paint, openLevels) => {
    const kids = () => (typeof i.kids === "function" ? i.kids() : i.kids || []).filter((k) => k.value > 0).sort((a, b) => b.value - a.value);
    const can = typeof i.kids === "function" || i.kids?.length > 0, acts = can || i.pick, line = document.createElement("div"), box = document.createElement("div");
    line.className = `orow d${Math.min(depth, 3)}`;
    line.innerHTML = `<${acts ? `button type="button" ${can ? `aria-expanded="false"` : ""}` : "div"} class="oname" style="padding-left:${depth * 18}px" title="${esc(i.title || i.label)}"><i class="otog">${can ? "▸" : ""}</i><span>${esc(i.label)}${i.sub ? ` <small>${esc(i.sub)}</small>` : ""}</span></${acts ? "button" : "div"}>
      <span class="otrack"><i style="width:${Math.max(0.3, (i.value / top) * 100)}%;background:${paint || css("--c4")}"></i></span>${format ? `<span class="num oval">${esc(format(i.value))}</span>` : ""}<b class="num">${share(i.value)}</b><span class="oact">${i.action || ""}${i.help ? `<button type="button" class="ohelp" aria-label="Explicar ${esc(i.label)}" title="Explicar">?</button>` : ""}</span>`;
    box.hidden = true;
    parent.append(line, box);
    const button = line.querySelector(".oname");
    const toggle = (levels = 0) => {
      box.hidden = !box.hidden;
      line.querySelector(".otog").textContent = box.hidden ? "▸" : "▾";
      button.setAttribute("aria-expanded", String(!box.hidden));
      if (!box.hidden && !box.childElementCount) level(box, kids(), depth + 1, paint, levels);
    };
    if (can) line.addEventListener("click", (e) => { if (!e.target.closest(".oact")) toggle(); });
    else if (i.pick) { line.classList.add("pick"); line.addEventListener("click", (e) => { if (!e.target.closest(".oact")) i.pick(); }); }
    line.querySelector(".ohelp")?.addEventListener("click", i.help);
    if (can && openLevels > 0) toggle(openLevels - 1);
  };
  level(el, roots, 0, null, open);
}
