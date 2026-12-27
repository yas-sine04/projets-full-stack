// Lance l'application compilée sur une base neuve, avec les données de démonstration.
import { execFileSync, spawn } from "node:child_process";
import { fileURLToPath } from "node:url";

const path = (p) => fileURLToPath(new URL(p, import.meta.url));
const admin = new URL(process.env.TEST_DATABASE_URL ?? "postgresql://postgres:postgres@localhost:5432/postgres");
for (const sql of ["DROP DATABASE IF EXISTS comptoir_e2e WITH (FORCE)", "CREATE DATABASE comptoir_e2e"]) {
  execFileSync("psql", [admin.href, "-qc", sql], { stdio: "inherit" });
}
const server = spawn("java", ["-jar", path("../server/target/comptoir.jar")], {
  stdio: "inherit",
  env: {
    ...process.env,
    DATABASE_URL: `jdbc:postgresql://${admin.host}/comptoir_e2e`,
    DATABASE_USER: admin.username,
    DATABASE_PASSWORD: admin.password,
    WEB_LOCATION: `file:${path("../web/dist/")}`,
    WEBHOOK_SECRET: "secret-reserve-aux-tests-e2e",
    PAYMENT_SIMULATOR: "true",
    DEMO_DATA: "true",
    PAYMENT_WINDOW: "15m",
    EXPIRY_CHECK: "1s",
    COMPTOIR_ATTEMPTSPERMINUTE: "1000",
    COMPTOIR_BCRYPTCOST: "4",
  },
});
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => server.kill("SIGTERM"));
server.on("exit", (code) => process.exit(code === 143 ? 0 : (code ?? 1)));
