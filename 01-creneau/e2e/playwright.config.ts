import { defineConfig, devices } from "@playwright/test";

const PORT = 4101;

export default defineConfig({
  testDir: ".",
  // Les scénarios partagent une base mais visent des salles ou horaires distincts : ils peuvent être simultanés.
  fullyParallel: true,
  workers: 4,
  timeout: 25_000,
  use: { actionTimeout: 5_000, baseURL: `http://localhost:${PORT}`, locale: "fr-FR", trace: "retain-on-failure" },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
  webServer: {
    command: "node server.mjs",
    url: `http://localhost:${PORT}/api/health`,
    env: { PORT: String(PORT) },
    gracefulShutdown: { signal: "SIGTERM", timeout: 5000 },
  },
});
