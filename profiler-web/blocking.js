// Waits tab: moments when the main thread stopped to wait for a file, a database, a sleep or another thread.
import { esc, fmt, sum, peak, dur, ms, css, level, splitFrame, card, stat, pill, empty, table, copyButton } from "./util.js";
import { openBars } from "./bars.js";
import { ownerNamed } from "./stacks.js";
import { show } from "./explain-panel.js";

const $ = (id) => document.getElementById(id);
/** kind -> [name, colour, what it means, how to solve] */
export const KINDS = {
  network: ["Rede ou banco de dados", "--c6", "A thread principal esperou a resposta de outro computador ou de um banco de dados (MySQL, Redis, um site).", "O plugin deve fazer isso fora da thread principal. Veja se a configuração dele tem modo assíncrono, cache ou conexão agrupada; se não, mande este caminho ao autor."],
  read: ["Ler arquivo", "--c4", "A thread principal esperou o disco entregar um arquivo.", "Se for um plugin, ele deveria carregar o arquivo antes ou fora da thread principal. Se for o mundo, um disco SSD resolve."],
  write: ["Gravar arquivo", "--c2", "A thread principal esperou o disco gravar.", "Aumente o intervalo de salvamento do plugin ou ligue o salvamento assíncrono, se ele tiver."],
  sync: ["Confirmar no disco", "--c5", "A thread principal mandou o disco confirmar que gravou tudo, a operação mais lenta de todas.", "Comum em bancos H2 dentro do servidor. Prefira MySQL ou um plugin que grave fora da thread principal."],
  sleep: ["Dormindo", "--danger", "Um código mandou a thread principal parar por um tempo (Thread.sleep).", "Nunca é aceitável na thread principal. Remova o plugin ou peça a correção ao autor."],
  wait: ["Esperando outra thread", "--c7", "A thread principal ficou parada esperando um trabalho de outra thread terminar.", "É um trabalho assíncrono usado do jeito errado (esperar com join ou get). Mande este caminho ao autor."],
};

/** [{ kind, target, total, count, max (ms), first, stack, owner }], the owner being the first plugin on the stack. */
export function waitsOf(r) {
  const owner = ownerNamed(r);
  return (r.blocking || []).map(([kind, target, nanos, count, max, first, stack]) => {
    const plugin = stack.map(owner).find((o) => o.plugin), where = stack.find((f) => owner(f).plugin) || stack.find((f) => /^(net\.minecraft|io\.papermc|ca\.spottedleaf|org\.bukkit)/.test(f)) || stack[0] || "?";
    return { kind, target, total: nanos / 1e6, count, max: max / 1e6, first, stack, plugin: plugin?.name || "", owner: plugin?.name || "O próprio servidor", where };
  });
}

export function renderBlocking(el, r, o) {
  if (!r.blocking) { el.innerHTML = empty(r.meta.trigger ? "A caixa-preta não mede isto. Grave com <code>/dream profiler start</code>." : "Esta gravação é de uma versão anterior, que não media esperas. Grave outra."); return; }
  const list = waitsOf(r), total = sum(list.map((w) => w.total)), longest = peak(list.map((w) => w.max)), plugins = list.filter((w) => w.plugin), share = sum(plugins.map((w) => w.total)), worst = [...plugins].sort((a, b) => b.total - a.total)[0];
  const note = `<p class="muted small">Só entram esperas a partir de 1 ms (20 ms ao esperar outra thread). Bancos SQLite leem o disco por conta própria e não aparecem aqui: procure “sqlite” na aba CPU.</p>`;
  if (!list.length) { el.innerHTML = `<div class="finding good"><span class="dot" aria-hidden="true">✓</span><div><div class="ftitle">A thread principal não ficou esperando ninguém</div><div class="muted">Nenhum arquivo, banco de dados ou trava segurou o tick por mais de 1 ms.</div></div></div>${note}`; return; }
  el.innerHTML = `<div class="grid g4">${stat("Tempo parado", ms(total), `${fmt(total / (r.meta.durationMs / 60000), 1)} ms por minuto`, level(total / r.meta.durationMs, 0.002, 0.02))}${stat("Maior espera", ms(longest), "um tick tem 50 ms", level(longest, 10, 50))}${stat("Por causa de plugins", ms(share), worst ? `mais: ${esc(worst.owner)}` : "nenhum", level(share / r.meta.durationMs, 0.001, 0.01))}${stat("Quantas vezes", fmt(sum(list.map((w) => w.count)), 0), `${list.length} lugares diferentes do código`)}</div>
    ${card("Quem fez o tick esperar", `<div id="b-bars"></div>`, "plugin, motivo e lugar do código")}${card("Todas as esperas", `<div id="b-table"></div>`, "clique para ver o caminho e como resolver")}${note}`;
  const chunk = ["Esperando um chunk", "", "Um código pediu um chunk que não estava pronto, e a thread principal esperou ele ser carregado ou gerado.", "Acontece ao teleportar para longe ou quando um plugin lê blocos distantes. Pré-gere o mundo com um plugin como o Chunky; plugins podem usar getChunkAtAsync ou teleportAsync."];
  const open = (w) => { const k = w.kind === "wait" && w.stack.some((f) => /BlockableEventLoop\.(waitForTasks|managedBlock)/.test(f)) ? chunk : KINDS[w.kind]; show(w.owner, k[0], `<div class="nums"><div><b>${ms(w.total)}</b><span class="muted small">no total, em ${fmt(w.count, 0)} ${w.count === 1 ? "vez" : "vezes"}</span></div><div><b>${ms(w.max)}</b><span class="muted small">a mais longa</span></div></div><h3>O que é</h3><p>${esc(k[2])}</p>${w.target ? `<h3>${w.kind === "network" ? "Endereço" : "Arquivo"}</h3><p class="mono">${esc(w.target)}</p>` : ""}<h3>Como resolver</h3><p>${esc(k[3])}</p>
    <h3>Caminho no código</h3><ol class="stack-list mono">${w.stack.map((f) => `<li class="${ownerNamed(r)(f).plugin ? "mine" : ""}">${esc(f)}</li>`).join("")}</ol><p>${copyButton(`${k[0]}: ${fmt(w.total, 1)} ms, ${w.count}x\n${w.stack.map((f) => "  " + f).join("\n")}`, "copiar caminho")}</p>`); };
  const owners = new Map();
  for (const w of list) { if (!owners.has(w.owner)) owners.set(w.owner, new Map()); const k = owners.get(w.owner); if (!k.has(w.kind)) k.set(w.kind, []); k.get(w.kind).push(w); }
  openBars($("b-bars"), [...owners].map(([label, kinds]) => ({ label, value: sum([...kinds.values()].flat().map((w) => w.total)), color: css(list.some((w) => w.owner === label && w.plugin) ? "--c6" : "--c8"), kids: [...kinds].map(([kind, ws]) => ({ label: KINDS[kind][0], value: sum(ws.map((w) => w.total)), color: css(KINDS[kind][1]), kids: ws.map((w) => ({ label: splitFrame(w.where)[1], sub: w.target, title: w.where, value: w.total, pick: () => open(w) })) })) })), { format: ms, open: 2 });
  table($("b-table"), [{ label: "Quem", value: (w) => w.owner, html: (w) => (w.plugin ? `<b>${esc(w.owner)}</b>` : `<span class="muted">${esc(w.owner)}</span>`) }, { label: "Motivo", value: (w) => KINDS[w.kind][0], html: (w) => pill(KINDS[w.kind][0], w.kind === "sleep" ? "bad" : w.plugin ? "warn" : "") }, { label: "O quê", value: (w) => `${w.target} ${w.where}`, html: (w) => `${esc(w.target || splitFrame(w.where)[1])}`, cls: "mono name" }, { label: "Vezes", num: 1, value: (w) => w.count, html: (w) => fmt(w.count, 0) }, { label: "Maior", num: 1, value: (w) => w.max, html: (w) => ms(w.max) }, { label: "Total", num: 1, value: (w) => w.total, html: (w) => ms(w.total) }, { label: "Primeira", num: 1, value: (w) => w.first, html: (w) => dur(Math.max(0, w.first)) }], list, { sort: 5, filter: o.filter, search: "Filtrar plugin, arquivo ou motivo…", onRow: open });
}
