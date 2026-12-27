// Compile et lance Vigie sur une base neuve, à côté d'un faux site que les tests peuvent mettre en panne
// (POST /mode) et qui reçoit aussi les webhooks (GET /hooks pour les relire).
import { execFileSync, spawn } from "node:child_process";
import { rmSync } from "node:fs";
import { createServer } from "node:http";
import { DatabaseSync } from "node:sqlite";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("..", import.meta.url));
const db = `${root}e2e/.tmp-vigie.db`;
for (const suffix of ["", "-wal", "-shm"]) rmSync(db + suffix, { force: true });

let up = true;
const hooks = [];
createServer((req, res) => {
  let body = "";
  req.on("data", (c) => (body += c)).on("end", () => {
    if (req.url === "/mode") up = body === "up";
    else if (req.url === "/hook") hooks.push({ signature: req.headers["x-vigie-signature"], ...JSON.parse(body) });
    else if (req.url === "/hooks") return res.end(JSON.stringify(hooks));
    else if (req.url === "/site") res.statusCode = up ? 200 : 503;
    res.end("ok");
  });
}).listen(4112, "127.0.0.1");

execFileSync("go", ["build", "-o", "e2e/.tmp-vigie", "."], { cwd: root, stdio: "inherit" });
const vigie = spawn(`${root}e2e/.tmp-vigie`, {
  stdio: "inherit",
  env: {
    ...process.env, VIGIE_ADDR: "127.0.0.1:4102", VIGIE_DB: db, VIGIE_PASSWORD: "demo-vigie-2026", VIGIE_ALLOW_PRIVATE: "true",
    VIGIE_WEBHOOK_URL: "http://127.0.0.1:4112/hook", VIGIE_WEBHOOK_SECRET: "secret-webhook-e2e",
  },
});
vigie.on("exit", (code) => process.exit(code ?? 0));
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => vigie.kill("SIGTERM"));

// Une sonde en pause avec un mois d'historique, pour les graphiques.
while (!(await fetch("http://127.0.0.1:4102/api/health").then((r) => r.ok, () => false))) await new Promise((r) => setTimeout(r, 50));
const sql = new DatabaseSync(db, { timeout: 5000 });
const now = Date.now();
sql.exec("BEGIN IMMEDIATE");
sql.exec(`INSERT INTO monitors (name, url, interval_s, timeout_ms, failure_threshold, paused, state, next_check_at, last_checked_at)
  VALUES ('Historique', 'http://127.0.0.1:4112/historique', 300, 5000, 2, 1, 'up', 0, ${now})`);
const insert = sql.prepare("INSERT INTO checks (monitor_id, at, ok, status, latency_ms, error) VALUES (1, ?, ?, ?, ?, ?)");
for (let i = 30 * 288; i > 0; i--) {
  const down = (i > 90 && i < 100) || (i > 2600 && i < 2700);
  insert.run(now - i * 300_000, down ? 0 : 1, down ? 503 : 200, Math.round(120 + 40 * Math.sin(i / 25) + 30 * Math.random()), down ? "Code HTTP 503" : "");
}
sql.exec(`INSERT INTO incidents (monitor_id, started_at, resolved_at, cause) VALUES
  (1, ${now - 2699 * 300_000}, ${now - 2600 * 300_000}, 'Code HTTP 503'), (1, ${now - 99 * 300_000}, ${now - 90 * 300_000}, 'Code HTTP 503')`);
sql.exec("COMMIT");
sql.close();
