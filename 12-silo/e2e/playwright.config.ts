import { defineConfig, devices } from "@playwright/test";

const PORT = 4112;

export default defineConfig({
  testDir: ".",
  // Chaque scénario crée ses propres compartiments : ils peuvent être simultanés.
  fullyParallel: true,
  workers: 4,
  timeout: 30_000,
  use: { actionTimeout: 7_000, baseURL: `http://localhost:${PORT}`, locale: "fr-FR", trace: "retain-on-failure" },
  // Sans locale UTF-8, Chromium renonce aux noms de fichiers accentués.
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"], launchOptions: { env: { ...process.env, LC_ALL: "C.UTF-8" } } } }],
  webServer: {
    command: "node server.mjs",
    url: `http://localhost:${PORT}/-/health`,
    env: { PORT: String(PORT) },
    timeout: 90_000,
    gracefulShutdown: { signal: "SIGTERM", timeout: 10_000 },
  },
});
