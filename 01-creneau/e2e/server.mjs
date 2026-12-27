// Lance l'application compilée sur une base neuve, remplie avec les données de démonstration.
import { execFileSync } from "node:child_process";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";

const server = fileURLToPath(new URL("../server/", import.meta.url));
const pg = createRequire(server)("pg");
const adminUrl = process.env.TEST_DATABASE_URL ?? "postgres://postgres:postgres@localhost:5432/postgres";

const client = new pg.Client(adminUrl);
await client.connect();
await client.query("DROP DATABASE IF EXISTS creneau_e2e WITH (FORCE)");
await client.query("CREATE DATABASE creneau_e2e");
await client.end();

const url = new URL(adminUrl);
url.pathname = "/creneau_e2e";
Object.assign(process.env, {
  DATABASE_URL: url.href,
  APP_ORIGIN: `http://localhost:${process.env.PORT}`,
  WEB_DIR: fileURLToPath(new URL("../web/dist", import.meta.url)),
  LOG_LEVEL: "warn",
});
execFileSync(process.execPath, ["dist/seed.js"], { cwd: server, stdio: "inherit" });
await import("../server/dist/main.js");
