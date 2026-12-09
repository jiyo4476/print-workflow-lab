// End-to-end tests of the dashboard and API in a real browser (src/test/e2e). `npm run e2e`
// builds the WAR, starts it on Tomcat with a fresh PRINTLAB_HOME in target/e2e and a throwaway
// PostgreSQL in Docker, feeds it seeded sample runs, and drives it with Chromium. It is not part
// of `npm test`: that stays the fast jsdom suite.
import { defineConfig, devices } from '@playwright/test';
import { BASE_URL, DB_CONTAINER } from './src/test/e2e/support/env.mjs';
import { holdRunLock } from './src/test/e2e/support/run-lock.mjs';

// Before Playwright starts the web server, in the one process it never force-kills: one run per
// checkout, and this run's database is removed when it ends, even when the server misses its
// startup timeout (run-lock.mjs).
holdRunLock();

export default defineConfig({
  testDir: 'src/test/e2e',
  outputDir: 'target/e2e/results',
  // One app, one database, and specs that retry and reprint jobs: run them one at a time.
  workers: 1,
  fullyParallel: false,
  forbidOnly: Boolean(process.env.CI),
  reporter: [['list'], ['html', { outputFolder: 'target/e2e/report', open: 'never' }]],
  globalTeardown: './src/test/e2e/support/teardown.mjs',
  use: {
    baseURL: BASE_URL,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  projects: [
    { name: 'seed', testMatch: /seed\.setup\.mjs$/ },
    {
      name: 'chromium',
      testMatch: /\.spec\.mjs$/,
      dependencies: ['seed'],
      use: { ...devices['Desktop Chrome'] },
    },
  ],
  webServer: {
    // The launcher gets this run's container name here, not from the environment: the name
    // carries the run id it checks the lock against.
    command: `node src/test/e2e/support/server.mjs ${DB_CONTAINER}`,
    url: `${BASE_URL}/api/health`,
    // The first run downloads Tomcat and builds the WAR.
    timeout: 600_000,
    // Never reuse a server: the specs need the database and folders this run seeded.
    reuseExistingServer: false,
    stdout: 'pipe',
  },
});
