import { defineConfig, devices } from '@playwright/test';

// Dedicated Playwright config for the specs that need a bare installation: no
// pre-seeded admin and no AI configuration.
//
// Why a separate config: they need a different docker stack
// (docker-compose.e2e.setup.yml) on different host ports (5174 / 8081). Playwright
// has no project-scoped `globalSetup`, so isolating the bring-up/tear-down into
// its own config is the cleanest fit.
//
// Order matters: with one worker the files run alphabetically, so the setup wizard
// meets the empty installation first and no-ai-lifecycle.spec.ts uses the admin it
// created (or creates one itself when it runs alone).
//
// Run via `npm run test:setup`. The main suite continues to run via `npm test`
// against the seeded stack — playwright.config.ts excludes these specs via
// `testIgnore` so they don't get picked up there.

// The *ViaApi helpers default to the main stack's backend on 8080.
process.env.E2E_API_BASE ??= 'http://localhost:8081';

const baseURL = process.env.E2E_SETUP_BASE_URL ?? 'http://localhost:5174';

export default defineConfig({
  testDir: './tests',
  testMatch: ['**/auth-setup-wizard.spec.ts', '**/no-ai-lifecycle.spec.ts'],
  // Spinning up the variant stack on first run takes ~30–60s for Docker image
  // builds, plus per-test fetches against a cold backend — bump generously over
  // the main 30s default.
  timeout: 60_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 2 : 0,
  workers: 1,
  reporter: process.env.CI
    ? [['github'], ['html', { open: 'never' }], ['list']]
    : 'list',
  globalSetup: './global-setup-setup.ts',
  globalTeardown: './global-teardown-setup.ts',
  use: {
    baseURL,
    trace: 'on-first-retry',
    screenshot: 'only-on-failure',
    video: 'retain-on-failure',
    extraHTTPHeaders: {
      Accept: 'application/json',
    },
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'] },
    },
  ],
});
