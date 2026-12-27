// Lance le serveur compilé sur un dossier neuf, avec les données de démonstration.
import { spawn } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";

const folder = mkdtempSync(join(tmpdir(), "pouls-e2e-"));
const server = spawn("java", ["-jar", fileURLToPath(new URL("../server/target/pouls.jar", import.meta.url))], {
  stdio: "inherit",
  env: { ...process.env, POULS_DATA: folder, POULS_PASSWORD: "demo-pouls-2026", DEMO_DATA: "true" },
});
for (const signal of ["SIGTERM", "SIGINT"]) process.on(signal, () => server.kill("SIGTERM"));
server.on("exit", (code) => { rmSync(folder, { recursive: true, force: true }); process.exit(code === 143 ? 0 : (code ?? 1)); });
