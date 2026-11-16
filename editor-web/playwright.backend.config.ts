import { defineConfig } from "@playwright/test";

// Build the executable server from the reactor root before running this suite.
export default defineConfig({
  testDir: "./e2e/real-backend",
  workers: 1,
  timeout: 45_000,
  use: {
    baseURL: "http://127.0.0.1:4174",
    viewport: { width: 1440, height: 900 },
    trace: "retain-on-failure"
  },
  webServer: {
    command: "node e2e/start-real-backend.mjs",
    url: "http://127.0.0.1:4174/api/v1/settings",
    reuseExistingServer: false,
    gracefulShutdown: { signal: "SIGTERM", timeout: 10_000 },
    timeout: 60_000
  }
});
