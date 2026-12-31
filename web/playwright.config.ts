import fs from 'node:fs';
import { chromium, defineConfig } from '@playwright/test';

/**
 * Resolve a headless Chromium executable portably:
 * 1. Explicit PLAYWRIGHT_CHROME_PATH override
 * 2. Playwright's own bundled Chromium (when `npx playwright install chromium` has been run)
 * 3. Preinstalled system Chrome / Chromium fallback
 */
function resolveChromiumExecutable(): string | undefined {
  const override = process.env.PLAYWRIGHT_CHROME_PATH?.trim();
  if (override && fs.existsSync(override)) {
    return override;
  }

  try {
    const bundled = chromium.executablePath();
    if (bundled && fs.existsSync(bundled)) {
      return undefined; // Let Playwright use its default managed binary
    }
  } catch {
    // Fall through to system browser probe
  }

  const candidates = [
    '/usr/bin/google-chrome',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  ];
  return candidates.find((p) => fs.existsSync(p));
}

const executablePath = resolveChromiumExecutable();
const isLiveOnly =
  process.argv.some((arg) => arg === '--project=live' || arg === 'live') &&
  !process.argv.some((arg) => arg === '--project=mock' || arg === 'mock');

const MOCK_PORT = 5174;
const MOCK_URL = `http://127.0.0.1:${MOCK_PORT}`;
const LIVE_URL = process.env.PLAYWRIGHT_LIVE_URL || 'http://127.0.0.1:5175';

export default defineConfig({
  testDir: './e2e',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 45_000,
  expect: {
    timeout: 10_000,
  },
  reporter: [
    ['list'],
    ['html', { outputFolder: 'playwright-report', open: 'never' }],
  ],
  use: {
    headless: true,
    viewport: { width: 1440, height: 900 },
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    launchOptions: {
      ...(executablePath ? { executablePath } : {}),
      args: ['--no-sandbox', '--disable-dev-shm-usage'],
    },
  },
  projects: [
    {
      name: 'mock',
      testMatch: /admin-mock\.spec\.ts/,
      use: {
        baseURL: MOCK_URL,
      },
    },
    {
      name: 'live',
      testMatch: /admin-live\.spec\.ts/,
      use: {
        baseURL: LIVE_URL,
      },
    },
  ],
  webServer: isLiveOnly
    ? undefined
    : {
        command: `VITE_USE_MOCK=true npx vite --port ${MOCK_PORT} --strictPort --host 127.0.0.1`,
        url: MOCK_URL,
        reuseExistingServer: false,
        timeout: 30_000,
      },
});
