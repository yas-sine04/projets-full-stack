// Lance l'application compilée sur une base neuve, avec les données de démonstration.
import { execFileSync, spawn } from "node:child_process";
import { fileURLToPath } from "node:url";

const admin = new URL(process.env.TEST_DATABASE_URL ?? "postgresql://postgres:postgres@localhost:5432/postgres");
for (const sql of ["DROP DATABASE IF EXISTS carreau_e2e WITH (FORCE)", "CREATE DATABASE carreau_e2e"]) {
  execFileSync("psql", [admin.href, "-qc", sql], { stdio: "inherit" });
}
const server = spawn("java", ["-jar", fileURLToPath(new URL("../server/target/carreau.jar", import.meta.url))], {
  stdio: "inherit",
  env: {
    ...process.env,
    DATABASE_URL: `jdbc:postgresql://${admin.host}/carreau_e2e`,
    DATABASE_USER: admin.username,
    DATABASE_PASSWORD: admin.password,
    DEMO_DATA: "true",
    ATTEMPTS_PER_MINUTE: "1000",
    PASSWORD_ITERATIONS: "1000",
  },
});
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => server.kill("SIGTERM"));
server.on("exit", (code) => process.exit(code === 143 ? 0 : (code ?? 1)));
