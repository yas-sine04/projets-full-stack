// Beaucoup de parties à la fois, un arrêt brutal au milieu, puis la vérification : aucun coup annoncé ne doit manquer.
// node charge.mjs <jar> <parties> <secondes>   (TEST_DATABASE_URL ; ids des parties sur parties.txt dans le dossier courant)
import { execFileSync, spawn } from "node:child_process";
import { writeFileSync } from "node:fs";
const [jar, pairs, seconds] = [process.argv[2], +process.argv[3], +process.argv[4]], port = 4180, base = `http://localhost:${port}/api`;
const admin = new URL(process.env.TEST_DATABASE_URL);
for (const q of ["DROP DATABASE IF EXISTS roque_charge WITH (FORCE)", "CREATE DATABASE roque_charge"]) execFileSync("psql", [admin.href, "-qc", q]);
const env = { ...process.env, PORT: port, DATABASE_URL: `jdbc:postgresql://${admin.host}/roque_charge`, DATABASE_USER: admin.username, DATABASE_PASSWORD: admin.password, TRUST_PROXY: "true" };
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
let server;
const start = async () => { server = spawn("java", ["-jar", jar], { env, stdio: "ignore" }); for (;;) { try { if ((await fetch(`${base}/health`)).ok) return; } catch { /* pas encore */ } await sleep(100); } };
const call = async (method, path, cookie, body, n = 0) => { const r = await fetch(base + path, { method, headers: { "content-type": "application/json", "x-forwarded-for": `10.9.${n >> 8}.${n & 255}`, cookie: cookie ?? "" }, body: method === "GET" ? undefined : JSON.stringify(body ?? {}) }); return { status: r.status, data: await r.json(), cookie: r.headers.get("set-cookie")?.split(";")[0] }; };
await start();
const games = [];
for (let i = 0; i < pairs; i += 20) await Promise.all(Array.from({ length: Math.min(20, pairs - i) }, async (_, k) => {
  const n = i + k, a = (await call("POST", "/guest", null, {}, n)).cookie, b = (await call("POST", "/guest", null, {}, n)).cookie;
  const c = (await call("POST", "/challenges", a, { minutes: 30, increment: 5, rated: false, color: "white" })).data.id;
  games.push({ id: (await call("POST", `/challenges/${c}/accept`, b)).data.game, cookies: [a, b], seen: [], over: false });
}));
const delays = [], answers = [];
let running = true, down = false;
const hear = (g, side) => new Promise((ready) => {
  const ws = new WebSocket(`ws://localhost:${port}/api/live`, { headers: { cookie: g.cookies[side] } });
  ws.onopen = () => ws.send(JSON.stringify({ do: "watch", topic: `game:${g.id}` }));
  ws.onmessage = (e) => { const m = JSON.parse(e.data); if (m.type === "watching") ready(ws); if (m.type !== "game" || !m.last) return; if (side === 0) { g.seen[m.game.count - 1] = m.last.uci; } if (g.sent?.uci === m.last.uci && g.sent.side !== side) { delays.push(performance.now() - g.sent.at); g.sent = null; } if (m.game.status !== "playing") g.over = true; else g.next?.(m.game); };
});
const { WebSocket } = await import(process.env.WS ?? "ws").then((m) => ({ WebSocket: m.WebSocket ?? m.default }));
await Promise.all(games.map((g) => Promise.all([hear(g, 0), hear(g, 1)])));
const playGame = async (g) => {
  let state = (await call("GET", `/games/${g.id}`)).data;
  while (running && !down && !g.over && state?.legal.length) {
    await sleep(700 + Math.random() * 600);
    if (down || !running) return;
    const side = state.turn === "white" ? 0 : 1, uci = state.legal[Math.floor(Math.random() * state.legal.length)], next = new Promise((r) => { g.next = r; setTimeout(r, 5000); });
    g.sent = { uci, side, at: performance.now() };
    const t = performance.now();
    try { const r = await call("POST", `/games/${g.id}/moves`, g.cookies[side], { ply: state.count, uci }); if (r.status === 200) { answers.push(performance.now() - t); g.seen[state.count] = uci; } else if (!g.over) console.log("refus", r.status, r.data.message); } catch { return; }
    if (g.over) return;
    state = await next;
  }
};
const work = games.map(playGame);
await sleep(seconds * 1000);
down = true; server.kill("SIGKILL");
await new Promise((r) => server.once("exit", r));
await Promise.all(work);
const known = games.map((g) => [...g.seen]);
const t = performance.now(); await start(); const back = performance.now() - t;
let lost = 0, moves = 0;
for (const [i, g] of games.entries()) { const now = (await call("GET", `/games/${g.id}`)).data.moves; moves += known[i].length; known[i].forEach((u, k) => { if (u && now[k]?.uci !== u) lost++; }); if (now.length > known[i].length + 1) console.log("coup inconnu", g.id); }
const q = (a, p) => a.sort((x, y) => x - y)[Math.floor(a.length * p)]?.toFixed(1);
console.log(`${pairs} parties, ${pairs * 2} liaisons, ${(answers.length / seconds).toFixed(0)} coups/s`);
console.log(`réponse : médiane ${q(answers, .5)} ms, 99 % ${q(answers, .99)} ms ; arrivée chez l'adversaire : médiane ${q(delays, .5)} ms, 99 % ${q(delays, .99)} ms, pire ${q(delays, .9999)} ms (${delays.length})`);
console.log(`arrêt brutal après ${moves} coups annoncés : ${lost} perdu(s) ; de nouveau prêt en ${(back / 1000).toFixed(1)} s`);
writeFileSync("parties.txt", games.map((g) => g.id).join("\n"));
running = false;
if (process.env.THEN) execFileSync("sh", ["-c", process.env.THEN], { stdio: "inherit", env: { ...process.env, BASE: base } });
server.kill("SIGTERM");
process.exit(lost ? 1 : 0);
