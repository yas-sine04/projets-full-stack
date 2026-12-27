// Lance le serveur compilé sur une base et un dossier neufs, avec les données de démonstration.
import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const admin = new URL(process.env.TEST_DATABASE_URL ?? "postgresql://postgres:postgres@localhost:5432/postgres");
for (const sql of ["DROP DATABASE IF EXISTS loupe_e2e WITH (FORCE)", "CREATE DATABASE loupe_e2e"]) {
  execFileSync("psql", [admin.href, "-qc", sql], { stdio: "inherit" });
}
const data = mkdtempSync(join(tmpdir(), "loupe-e2e-"));
const server = spawn("java", ["-jar", fileURLToPath(new URL("../server/target/loupe.jar", import.meta.url))], {
  stdio: "inherit",
  env: {
    ...process.env,
    DATABASE_URL: `jdbc:postgresql://${admin.host}/loupe_e2e`,
    DATABASE_USER: admin.username,
    DATABASE_PASSWORD: admin.password,
    DATA_DIR: data,
    DEMO_DATA: "true",
    ATTEMPTS_PER_MINUTE: "1000",
  },
});
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => server.kill("SIGTERM"));
server.on("exit", (code) => {
  rmSync(data, { recursive: true, force: true });
  process.exit(code === 143 ? 0 : (code ?? 1));
});
