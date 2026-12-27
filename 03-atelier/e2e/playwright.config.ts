import { defineConfig, devices } from "@playwright/test";

export default defineConfig({
  testDir: ".",
  // Chaque scénario crée ses comptes et son tableau : ils sont indépendants.
  fullyParallel: true,
  workers: 4,
  timeout: 25_000,
  use: { actionTimeout: 5_000, baseURL: "http://localhost:4103", locale: "fr-FR", trace: "retain-on-failure" },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
  webServer: {
    command: "./server.sh",
    url: "http://localhost:4103/api/health",
    gracefulShutdown: { signal: "SIGTERM", timeout: 5000 },
  },
});
