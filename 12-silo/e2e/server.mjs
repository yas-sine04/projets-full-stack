// Lance le serveur compilé sur six disques neufs, avec les données de démonstration.
import { spawn } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const folder = mkdtempSync(join(tmpdir(), "silo-e2e-"));
const server = spawn("java", ["-jar", fileURLToPath(new URL("../server/target/silo.jar", import.meta.url))], {
  stdio: "inherit",
  env: { ...process.env, SILO_DISKS: [1, 2, 3, 4, 5, 6].map((n) => join(folder, `disque-${n}`)).join(","), SILO_RESERVE_MB: "10", SILO_ROOT_KEY: "demo", SILO_ROOT_SECRET: "demo-silo-secret-2026", DEMO_DATA: "true" },
});
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => server.kill("SIGTERM"));
server.on("exit", (code) => { rmSync(folder, { recursive: true, force: true }); process.exit(code === 143 ? 0 : (code ?? 1)); });
