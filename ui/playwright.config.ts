import { defineConfig, devices } from '@playwright/test';

const port = Number(process.env.E2E_PORT ?? 18787);
// CI installs the matching browser. Set this to use one that is already on the machine.
const executablePath = process.env.E2E_BROWSER;

export default defineConfig({
  testDir: 'e2e',
  // One server with one database: tests make their own agents, so they can run side by side.
  fullyParallel: true,
  workers: 3,
  forbidOnly: Boolean(process.env.CI),
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['list'], ['html', { open: 'never' }]] : 'list',
  use: {
    baseURL: `http://127.0.0.1:${port}`,
    trace: 'retain-on-failure',
    launchOptions: executablePath ? { executablePath } : {},
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'] } }],
  webServer: {
    command: 'node e2e/server.mjs',
    // Opens once the server is up and its data is in place.
    url: `http://127.0.0.1:${port + 1}`,
    timeout: 180_000,
    reuseExistingServer: !process.env.CI,
    gracefulShutdown: { signal: 'SIGTERM', timeout: 10_000 },
  },
});
