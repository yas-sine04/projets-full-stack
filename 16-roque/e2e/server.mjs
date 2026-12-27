// Lance le serveur compilé sur une base neuve, avec le club de démonstration.
import { execFileSync, spawn } from "node:child_process";
import { fileURLToPath } from "node:url";

const admin = new URL(process.env.TEST_DATABASE_URL ?? "postgresql://postgres:postgres@localhost:5432/postgres");
for (const sql of ["DROP DATABASE IF EXISTS roque_e2e WITH (FORCE)", "CREATE DATABASE roque_e2e"]) execFileSync("psql", [admin.href, "-qc", sql], { stdio: "inherit" });
const server = spawn("java", ["-jar", fileURLToPath(new URL("../server/target/roque.jar", import.meta.url))], {
  stdio: "inherit",
  // Toutes les personnes des essais viennent de la même machine : chacune annonce sa propre adresse.
  env: { ...process.env, DATABASE_URL: `jdbc:postgresql://${admin.host}/roque_e2e`, DATABASE_USER: admin.username, DATABASE_PASSWORD: admin.password, DEMO_DATA: "true", TRUST_PROXY: "true" },
});
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => server.kill("SIGTERM"));
server.on("exit", (code) => process.exit(code === 143 ? 0 : (code ?? 1)));
