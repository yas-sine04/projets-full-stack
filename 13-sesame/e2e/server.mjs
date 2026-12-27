// Lance le serveur compilé sur une base neuve, et les deux applications d'exemple qui s'y connectent.
import { execFileSync, spawn } from "node:child_process";
import { fileURLToPath } from "node:url";

const admin = new URL(process.env.TEST_DATABASE_URL ?? "postgresql://postgres:postgres@localhost:5432/postgres"), address = `http://localhost:${process.env.PORT}`;
for (const sql of ["DROP DATABASE IF EXISTS sesame_e2e WITH (FORCE)", "CREATE DATABASE sesame_e2e"]) execFileSync("psql", [admin.href, "-qc", sql], { stdio: "inherit" });
const server = spawn("java", ["-jar", fileURLToPath(new URL("../server/target/sesame.jar", import.meta.url))], {
  stdio: "inherit",
  env: { ...process.env, SESAME_URL: address, SESAME_KEY: "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=", DATABASE_URL: `jdbc:postgresql://${admin.host}/sesame_e2e`, DATABASE_USER: admin.username, DATABASE_PASSWORD: admin.password, DEMO_DATA: "true" },
});

for (;;) {
  if (server.exitCode !== null) process.exit(1);
  if (await fetch(`${address}/health`).then((r) => r.ok, () => false)) break;
  await new Promise((r) => setTimeout(r, 200));
}
const app = spawn(process.execPath, [fileURLToPath(new URL("../exemple/app.mjs", import.meta.url))], { stdio: "inherit", env: { ...process.env, SESAME_URL: address, PORT: "9000" } });
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => { app.kill(); server.kill("SIGTERM"); });
server.on("exit", (code) => { app.kill(); process.exit(code === 143 ? 0 : (code ?? 1)); });
