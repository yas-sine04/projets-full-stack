import { defineConfig, devices } from "@playwright/test";

const PORT = 4110;

export default defineConfig({
  testDir: ".",
  // Chaque scénario crée ses propres comptes et sa comptabilité : ils peuvent être simultanés.
  fullyParallel: true,
  workers: 4,
  timeout: 30_000,
  use: { actionTimeout: 7_000, baseURL: `http://localhost:${PORT}`, locale: "fr-FR", trace: "retain-on-failure" },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
  webServer: {
    command: "node server.mjs",
    url: `http://localhost:${PORT}/api/health`,
    env: { PORT: String(PORT) },
    timeout: 90_000,
    gracefulShutdown: { signal: "SIGTERM", timeout: 10_000 },
  },
});
