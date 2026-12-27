// Lance le serveur compilé sur une base et un dossier neufs, avec les données de démonstration, et un exécuteur.
import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const admin = new URL(process.env.TEST_DATABASE_URL ?? "postgresql://postgres:postgres@localhost:5432/postgres");
for (const sql of ["DROP DATABASE IF EXISTS enclume_e2e WITH (FORCE)", "CREATE DATABASE enclume_e2e"]) {
  execFileSync("psql", [admin.href, "-qc", sql], { stdio: "inherit" });
}
const data = mkdtempSync(join(tmpdir(), "enclume-e2e-"));
const RUNNER_TOKEN = "jeton-commun-des-scenarios";
const common = { ...process.env, LC_ALL: "C.UTF-8", RUNNER_TOKEN };
const java = (jar, env) => spawn("java", ["-jar", fileURLToPath(new URL(`../${jar}`, import.meta.url))], { stdio: "inherit", env: { ...common, ...env } });

const server = java("server/target/enclume-server.jar", {
  DATABASE_URL: `jdbc:postgresql://${admin.host}/enclume_e2e`,
  DATABASE_USER: admin.username,
  DATABASE_PASSWORD: admin.password,
  DATA_DIR: data,
  DEMO_DATA: "true",
  ATTEMPTS_PER_MINUTE: "1000",
});
// L'exécuteur attend de lui-même que le serveur réponde. Sans isolation : les travaux sont ceux des scénarios.
const runner = java("runner/target/enclume-runner.jar", { SERVER_URL: `http://localhost:${process.env.PORT}`, EXECUTOR: "shell", CONCURRENCY: "4" });
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => { runner.kill("SIGTERM"); server.kill("SIGTERM"); });
server.on("exit", (code) => {
  runner.kill("SIGKILL");
  rmSync(data, { recursive: true, force: true });
  process.exit(code === 143 ? 0 : (code ?? 1));
});
