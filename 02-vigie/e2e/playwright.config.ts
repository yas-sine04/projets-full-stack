import { defineConfig, devices } from "@playwright/test";

export default defineConfig({
  testDir: ".",
  fullyParallel: true,
  workers: 3,
  timeout: 25_000,
  use: { actionTimeout: 5_000, baseURL: "http://localhost:4102", locale: "fr-FR", timezoneId: "Europe/Paris", trace: "retain-on-failure" },
  projects: [{ name: "chromium", use: { ...devices["Desktop Chrome"] } }],
  webServer: {
    command: "node server.mjs",
    url: "http://localhost:4102/api/health",
    timeout: 90_000,
    gracefulShutdown: { signal: "SIGTERM", timeout: 5000 },
  },
});
