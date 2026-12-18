// Talking to the server: the access token and the requests.
const cache = new Map();

/** The token comes in the link; it is kept for this tab and taken out of the address. */
export function readToken() {
  const m = location.hash.match(/[?&]t=([0-9a-f]+)/);
  if (m) {
    if (sessionStorage.getItem("dp-token") !== m[1]) cache.clear();
    sessionStorage.setItem("dp-token", m[1]);
    history.replaceState(null, "", location.pathname + location.hash.replace(/[?&]t=[0-9a-f]+/, ""));
  }
  return sessionStorage.getItem("dp-token") || "";
}

export class HttpError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

async function request(path, body) {
  const method = body === undefined ? "GET" : "POST";
  const res = await fetch("api/" + path, { method, body: method === "POST" ? JSON.stringify(body) : undefined, headers: { "X-Dream-Token": readToken() } });
  if (res.ok) return res;
  if (res.status === 401) throw new HttpError(401, "Token inválido ou ausente. Abra o link gerado por /dream profiler open.");
  let reason = "";
  if (method === "POST") {
    const known = { 403: path.includes("set") || path.includes("undo") ? "A edição está desligada: ligue profiler.web.edit no dream.yml." : "Os botões estão desligados: ligue profiler.web.controls no dream.yml.", 409: "Nada a fazer: já há uma gravação ou análise nesse estado." };
    try { reason = known[res.status] || (await res.json()).error; } catch { /* no details */ }
  }
  throw new HttpError(res.status, reason || `Erro ${res.status} ao carregar ${path}`);
}
export const api = async (path) => (await request(path)).json();
export const apiText = async (path) => (await request(path)).text();
export const post = async (path, body = {}) => (await request(path, body)).json();

/** A report by id. One just recorded may still be being written: waits for it. */
export function report(id, waiting) {
  if (!cache.has(id)) {
    const load = async () => {
      for (let i = 0; ; i++) {
        try { return await api("reports/" + id); } catch (e) {
          if (e.status !== 404 || i >= 25) throw e;
          waiting?.();
          await new Promise((r) => setTimeout(r, 1200));
        }
      }
    };
    const p = load();
    p.catch(() => cache.delete(id));
    cache.set(id, p);
    if (cache.size > 6) cache.delete(cache.keys().next().value); // reports can be big
  }
  return cache.get(id);
}
