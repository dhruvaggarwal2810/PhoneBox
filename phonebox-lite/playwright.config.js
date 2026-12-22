const { defineConfig } = require('@playwright/test');
module.exports = defineConfig({
  testDir: './tests',
  testMatch: '*.spec.js',
  timeout: 35000,
  workers: 1,
  use: {
    baseURL: 'http://127.0.0.1:8782',
    viewport: { width: 1024, height: 600 },
    launchOptions: process.env.PHONEBOX_CHROMIUM_PATH ? { executablePath: process.env.PHONEBOX_CHROMIUM_PATH } : {},
  },
  projects: [{ name: 'chromium', use: { browserName: 'chromium' } },
    { name: 'webkit', use: { browserName: 'webkit' } }],
  webServer: { command: 'python tests/serve_ui.py', url: 'http://127.0.0.1:8782', reuseExistingServer: false }
});
