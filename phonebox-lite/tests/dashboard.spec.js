const { test, expect } = require('@playwright/test');
const fs = require('fs');
const path = require('path');
const acorn = require('acorn');

test.beforeEach(async ({ request }) => {
  await request.post('/api/view', { headers: { 'X-PhoneBox-Key': 'a'.repeat(64) }, data: { view: 'clock' } }).catch(() => {});
});

async function savedKey(page, mode = 'desktop') {
  await page.addInitScript(m => {
    localStorage.setItem('pbl-key', 'a'.repeat(64));
    if (m) localStorage.setItem('pbl-mode', m);
  }, mode);
}

async function slideUp(page) {
  const box = page.viewportSize() || { width: 1024, height: 600 };
  const x = Math.round(box.width / 2);
  await page.mouse.move(x, box.height - 60);
  await page.mouse.down();
  await page.mouse.move(x, Math.round(box.height * 0.48));
  await page.mouse.up();
}

async function desktop(page) {
  await savedKey(page, 'desktop');
  await page.goto('/desktop/');
  await expect(page.locator('#live-status')).toHaveText('Desktop connected');
  await slideUp(page);
  await page.locator('nav [data-view="home"]').click();
}

test('the only tablet script parses as ES5', () => {
  const source = fs.readFileSync(path.join(__dirname, '../static/viewer.js'), 'utf8');
  expect(() => acorn.parse(source, { ecmaVersion: 5 })).not.toThrow();
  expect(source).not.toMatch(/\bfetch\s*\(|\bPromise\b|\bWebSocket\b|\.ellipse\s*\(/);
});

test('tablet defaults to lightweight Tablet Mode, hides navigation until slide-up, and switches to Desktop Mode', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('pbl-key', 'a'.repeat(64)));
  await page.goto('/');
  await expect(page.locator('#native-pane')).toBeVisible();
  await expect(page.locator('#native-pane')).toHaveClass(/nt-quiet/);
  await expect(page.locator('body')).toHaveClass(/tb-hidden/);
  await slideUp(page);
  await expect(page.locator('#native-pane')).not.toHaveClass(/nt-quiet/);
  await expect(page.locator('body')).not.toHaveClass(/tb-hidden/);
  await expect(page.locator('#status')).toHaveText('TABLET MODE', { timeout: 10000 });
  await page.locator('[data-nt-face="world"]').click();
  await expect(page.locator('#nt-world')).toHaveClass(/active/);
  await page.locator('#nt-open-cc').click();
  await expect(page.locator('#nt-modal')).toBeVisible();
  await page.locator('#cc-desk').click();
  await expect(page.locator('#status')).toHaveText('DESKTOP CONNECTED', { timeout: 20000 });
});

test('orange clock is the default and hides controls without margins', async ({ page }) => {
  await savedKey(page, 'desktop');
  await page.goto('/desktop/');
  await expect(page.locator('body')).toHaveClass(/face-orange/);
  await expect(page.locator('body')).toHaveClass(/controls-hidden/);
  await expect(page.locator('#stacked-hours')).toHaveText(/\d{2}/);
  await expect(page.locator('#stacked-minutes')).toHaveText(/:\d{2}/);
  const bounds = await page.locator('#page-clock').boundingBox();
  expect(bounds).toMatchObject({ x: 0, y: 0, width: 1024, height: 600 });
});

test('tablet image fills a wide viewport and renderer adapts after rotation in Desktop Mode', async ({ page }) => {
  await savedKey(page, 'desktop');
  await page.setViewportSize({ width: 1280, height: 600 });
  await page.goto('/');
  await expect(page.locator('#status')).toHaveText('DESKTOP CONNECTED', { timeout: 20000 });
  await expect.poll(() => page.locator('#screen').evaluate(image => image.naturalWidth), { timeout: 12000 }).toBe(1280);
  expect(await page.locator('#screen').boundingBox()).toMatchObject({ x: 0, y: 0, width: 1280, height: 600 });
  await page.setViewportSize({ width: 600, height: 1024 });
  await expect.poll(() => page.locator('#screen').evaluate(image => [image.naturalWidth, image.naturalHeight]), { timeout: 12000 }).toEqual([600, 1024]);
  expect(await page.locator('#screen').boundingBox()).toMatchObject({ x: 0, y: 0, width: 600, height: 1024 });
});

test('tablet pairs in Desktop Mode without downloading homeview logic when pbl-mode is desktop', async ({ page }) => {
  const requested = [], errors = [];
  page.on('request', request => requested.push(new URL(request.url()).pathname));
  page.on('pageerror', error => errors.push(error.message));
  await page.addInitScript(() => { window.fetch = undefined; window.Promise = undefined; localStorage.setItem('pbl-mode', 'desktop'); });
  await page.goto('/');
  await page.locator('#code').fill('123456'); await page.locator('#connect').click();
  await expect(page.locator('#status')).toHaveText('DESKTOP CONNECTED', { timeout: 20000 });
  await expect.poll(() => page.locator('#screen').evaluate(image => image.naturalWidth)).toBe(1024);
  expect(requested).not.toContain('/homeview.js');
  expect(requested).not.toContain('/homeview.css');
  expect(requested).not.toContain('/api/state');
  expect(errors).toEqual([]);
});

test('HomeView-style desktop face fits, renders real PC metrics, and opens clocks & settings', async ({ page }) => {
  await desktop(page);
  await expect(page.locator('#cpu')).not.toContainText('--');
  await expect(page.locator('#ram-detail')).toContainText('GB');
  expect(await page.evaluate(() => document.documentElement.scrollHeight)).toBe(600);
  await page.locator('nav [data-view="clock"]').click();
  await page.locator('[data-face="1"]').click();
  await expect(page.locator('#analog-clock')).toBeVisible();
  await page.locator('[data-face="9"]').click();
  await expect(page.locator('#world-clock')).toBeVisible();
  await page.locator('[data-face="11"]').click();
  await expect(page.locator('#night-clock')).toBeVisible();
  await page.locator('nav [data-view="settings"]').click();
  await expect(page.locator('#page-settings')).toHaveClass(/active/);
});

test('desktop focus timer and notes work, and controls send only allowed IDs', async ({ page }) => {
  await desktop(page);
  const requests = [];
  await page.route('**/api/control', async route => {
    requests.push(route.request().postDataJSON());
    await route.fulfill({ json: { ok: true } });
  });
  await page.locator('.shortcuts [data-shortcut="calculator"]').click();
  await expect.poll(() => requests.length).toBe(1);
  expect(requests[0]).toEqual({ kind: 'shortcut', id: 'calculator' });
  await page.locator('nav [data-view="focus"]').click();
  await page.locator('[data-duration="5"]').click();
  await page.locator('#focus-toggle').click();
  await expect(page.locator('#focus-toggle')).toHaveText('Pause');
  await page.waitForTimeout(1100);
  await page.locator('#focus-toggle').click();
  const remaining = await page.locator('#focus-time').textContent();
  await page.locator('nav [data-view="notes"]').click();
  await page.locator('#desk-note').fill('Stored on the desktop.');
  await page.reload();
  await slideUp(page);
  await page.locator('nav [data-view="notes"]').click();
  await expect(page.locator('#desk-note')).toHaveValue('Stored on the desktop.');
  await page.locator('nav [data-view="focus"]').click();
  await expect(page.locator('#focus-time')).toHaveText(remaining);
});

test('tablet touch coordinates reach the desktop renderer and portrait fits', async ({ page }) => {
  await savedKey(page, 'desktop'); await page.goto('/');
  await expect(page.locator('#status')).toHaveText('DESKTOP CONNECTED', { timeout: 20000 });
  const sent = [];
  await page.route('**/screen/input', async route => {
    const input = route.request().postDataJSON();
    if (input.type === 'tap') sent.push(input);
    await route.fulfill({ json: { ok: true } });
  });
  await page.locator('#screen').click({ position: { x: 100, y: 100 } });
  await expect.poll(() => sent.length).toBe(1);
  expect(sent[0].type).toBe('tap');
  expect(sent[0].x).toBeGreaterThan(0); expect(sent[0].x).toBeLessThan(1024);
  await page.setViewportSize({ width: 600, height: 1024 });
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
});

test('viewer marks lost image stream and recovers', async ({ page }) => {
  await savedKey(page, 'desktop'); await page.goto('/');
  await expect(page.locator('#status')).toHaveText('DESKTOP CONNECTED', { timeout: 20000 });
  await page.route('**/screen/frame.jpg?*', route => route.abort());
  await expect(page.locator('#status')).toHaveText('RECONNECTING', { timeout: 10000 });
  await expect(page.locator('#waiting')).toBeVisible();
  await page.unroute('**/screen/frame.jpg?*');
  await expect(page.locator('#status')).toHaveText('DESKTOP CONNECTED', { timeout: 15000 });
});

test('wallpapers and Apple Music full-screen lyrics never trap navigation and display synced word glow', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('pbl-key', 'a'.repeat(64)));
  await page.route('**/api/view', route => route.fulfill({ json: { ok: true } }));
  await page.route('**/api/lite', route => route.fulfill({
    json: {
      host: 'PC', at: Date.now(), cpu: 12, memory: { percent: 40 }, disk: { free: 1e11 },
      weather: { available: true, temp: 24, condition: 'Clear', city: 'Delhi', sunset: '17:30' },
      media: { available: true, title: 'Brownie', artist: 'Cheema Y & Gur Sidhu', album: 'Area 51', source: 'AppleInc.AppleMusicWin_nzyj5cx40ttqa!App', status: 'Playing', position: 37, duration: 120, canToggle: true, canNext: true, canPrevious: true, canSeek: true }
    }
  }));
  await page.route('**/api/lyrics', route => route.fulfill({
    json: {
      available: true, key: 'Brownie|Cheema Y & Gur Sidhu',
      synced: [
        { time: 20, text: '40 MM rose gold Rollie' },
        { time: 35, text: 'Farm house lai jaana haan, dass je chalauni goli' },
        { time: 46, text: 'Chalde toofanan ch vi kalla khadu' }
      ],
      plain: ''
    }
  }));
  await page.goto('/');
  await expect(page.locator('#status')).toHaveText('TABLET MODE', { timeout: 10000 });
  await slideUp(page);
  await page.locator('#nt-nav [data-nt="photos"]').click();
  await expect(page.locator('#nt-photos')).toHaveClass(/active/);
  await page.locator('#nt-open-wp').click();
  await expect(page.locator('#nt-modal')).toBeVisible();
  await expect(page.locator('#nt-modal .nt-wp-thumb').first()).toBeVisible();
  expect(await page.locator('#nt-modal .nt-wp-thumb').count()).toBeGreaterThanOrEqual(28);
  await page.locator('#nt-w-menu').click();
  await expect(page.locator('#nt-modal')).toBeHidden();
  await expect(page.locator('#nt-nav')).toBeVisible();
  await page.locator('#nt-nav [data-nt="music"]').click();
  await expect(page.locator('#nt-music')).toHaveClass(/active/);
  await expect(page.locator('#nt-m-artist')).toContainText('Area 51');
  await expect(page.locator('#nt-m-rem')).toContainText('-1:2');
  await expect(page.locator('#nt-lyr-offset')).toHaveText('AM +2.75s');
  await expect(page.locator('.nt-lyr-line.active')).toContainText('Farm house');
  await expect(page.locator('.nt-lyr-line.active .nt-lyr-word.sung').first()).toBeVisible();
  await page.locator('#nt-m-fulllyr').click();
  await expect(page.locator('#nt-music')).toHaveClass(/nt-m-full/);
  await expect(page.locator('#nt-m-menu')).toBeVisible();
  await page.locator('#nt-m-menu').click();
  await expect(page.locator('#nt-nav')).toBeVisible();
  await page.locator('#nt-nav [data-nt="home"]').click();
  await expect(page.locator('#nt-home')).toHaveClass(/active/);
});

test('12h clocks, Unsplash wallpapers, zero overflow on 1024x600 & 1024x500, and live Robot Cartoon tab work cleanly', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('pbl-key', 'a'.repeat(64)));
  await page.route('**/api/view', route => route.fulfill({ json: { ok: true } }));
  await page.setViewportSize({ width: 1024, height: 520 });
  await page.goto('/');
  await expect(page.locator('#status')).toHaveText('TABLET MODE', { timeout: 10000 });
  await expect(page.locator('#nt-o-ampm')).toHaveText(/^(AM|PM)$/);
  await expect(page.locator('#nt-p-img')).toHaveAttribute('src', /unsplash-starry-alp\.jpg/);
  await slideUp(page);
  const navBox = await page.locator('#nt-nav').boundingBox();
  expect(navBox.x).toBeGreaterThanOrEqual(0);
  expect(navBox.x + navBox.width).toBeLessThanOrEqual(1024);
  for (const tab of ['home', 'clock', 'photos', 'apps', 'focus', 'notes', 'robot']) {
    if (await page.locator('#native-pane').evaluate(n => n.className.indexOf('nt-quiet') !== -1)) await slideUp(page);
    await page.locator(`#nt-nav [data-nt="${tab}"]`).click();
    const fit = await page.evaluate(() => ({ sw: document.documentElement.scrollWidth, w: window.innerWidth }));
    expect(fit.sw).toBeLessThanOrEqual(fit.w);
  }
  await expect(page.locator('#nt-robot')).toHaveClass(/active/);
  await page.locator('#nt-r-style').click();
  await expect(page.locator('#nt-r-style')).toHaveText('Bot: Eilik');
  await page.locator('#nt-r-style').click();
  await expect(page.locator('#nt-r-style')).toHaveText('Bot: EMO');
  await page.locator('#nt-r-bar [data-rg="love"]').click();
  await expect(page.locator('#nt-r-speech')).toContainText('thank you');
  await page.locator('#nt-robot-canvas').click();
  await expect(page.locator('#nt-r-speech')).toContainText('tickles');
  const pxCount = await page.locator('#nt-robot-canvas').evaluate(c => c.width * c.height);
  expect(pxCount).toBeGreaterThan(0);
  await slideUp(page);
  await page.locator('#nt-nav [data-nt="clock"]').click();
  for (const fc of ['blush', 'modular', 'playful', 'kinetic', 'matrix']) {
    await page.locator(`#nt-face-picker [data-nt-face="${fc}"]`).click();
    await expect(page.locator(`#nt-${fc}`)).toHaveClass(/active/);
  }
  await expect(page.locator('#nt-mat-sub')).toContainText('Dhruv Aggarwal');
  await page.locator('#nt-face-picker [data-nt-face="nightface"]').click();
  await expect(page.locator('#nt-nightface')).toHaveClass(/active/);
  const nfH = await page.locator('#nt-nf-time').evaluate(el => el.getBoundingClientRect().height);
  expect(nfH).toBeGreaterThanOrEqual(240);
  await page.locator('#nt-face-picker [data-nt-face="nightglass"]').click();
  await expect(page.locator('#nt-nightglass')).toHaveClass(/active/);
  await expect(page.locator('#nt-ng-ap')).toHaveText(/^(AM|PM)$/);
  await page.locator('#nt-face-picker [data-nt-face="nightcurve"]').click();
  await expect(page.locator('#nt-nightcurve')).toHaveClass(/active/);
  await expect(page.locator('#nt-nc-arc-time')).toHaveText(/\d{1,2}:\d{2}/);
});

test('YouTube lyrics stay at 0.00s offset, Horoscope screen switches signs, and horizontal swipe changes windows', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('pbl-key', 'a'.repeat(64)));
  await page.route('**/api/view', route => route.fulfill({ json: { ok: true } }));
  await page.route('**/api/horoscope*', route => {
    const req = route.request();
    const isLeo = req.url().indexOf('sign=leo') !== -1 || (req.postData() || '').indexOf('leo') !== -1;
    route.fulfill({
      json: isLeo ? {
        available: true, sign: 'leo', name: 'Leo', symbol: '\u264C',
        dates: 'Jul 23 - Aug 22', element: 'Fire', planet: 'Sun',
        date: 'Monday, Dec 21', horoscope: 'Warm solar clarity puts you ahead on creative priorities today.',
        luckyNumber: 19, luckyColor: 'Gold', mood: 'Radiant', love: 91, career: 88, wellness: 86, source: 'live'
      } : {
        available: true, sign: 'aries', name: 'Aries', symbol: '\u2648',
        dates: 'Mar 21 - Apr 19', element: 'Fire', planet: 'Mars',
        date: 'Monday, Dec 21', horoscope: 'A focused start brings steady progress through the afternoon.',
        luckyNumber: 7, luckyColor: 'Warm Amber', mood: 'Focused', love: 84, career: 89, wellness: 82, source: 'live'
      }
    });
  });
  await page.route('**/api/lite', route => route.fulfill({
    json: {
      host: 'PC', at: Date.now(), cpu: 10, memory: { percent: 35 }, disk: { free: 1e11 },
      weather: { available: true, temp: 22, condition: 'Clear', city: 'Delhi', sunset: '17:30' },
      horoscope: {
        available: true, sign: 'aries', name: 'Aries', symbol: '\u2648',
        dates: 'Mar 21 - Apr 19', element: 'Fire', planet: 'Mars',
        date: 'Monday, Dec 21', horoscope: 'A focused start brings steady progress through the afternoon.',
        luckyNumber: 7, luckyColor: 'Warm Amber', mood: 'Focused', love: 84, career: 89, wellness: 82, source: 'live'
      },
      media: {
        available: true, title: 'Starboy', artist: 'The Weeknd', album: '',
        source: 'chrome.exe', status: 'Playing', position: 21, duration: 180, canToggle: true, canNext: true, canPrevious: true
      }
    }
  }));
  await page.route('**/api/lyrics', route => route.fulfill({
    json: {
      available: true, key: 'Starboy|The Weeknd',
      synced: [
        { time: 10, text: 'Early intro line' },
        { time: 20, text: 'Right on time YouTube line' },
        { time: 23.5, text: 'Too early if +2.75s applied!' }
      ],
      plain: ''
    }
  }));
  await page.goto('/');
  await expect(page.locator('#status')).toHaveText('TABLET MODE', { timeout: 10000 });
  // Swipe left twice: clock -> photos -> music
  await page.mouse.move(780, 300); await page.mouse.down(); await page.mouse.move(280, 305); await page.mouse.up();
  await expect(page.locator('#nt-photos')).toHaveClass(/active/);
  await page.mouse.move(780, 300); await page.mouse.down(); await page.mouse.move(280, 305); await page.mouse.up();
  await expect(page.locator('#nt-music')).toHaveClass(/active/);
  await expect(page.locator('#nt-lyr-offset')).toHaveText('YT +0.00s');
  await expect(page.locator('.nt-lyr-line.active')).toContainText('Right on time YouTube line');
  // Swipe left from Music -> Horoscope
  await page.mouse.move(780, 300); await page.mouse.down(); await page.mouse.move(280, 305); await page.mouse.up();
  await expect(page.locator('#nt-horoscope')).toHaveClass(/active/);
  await expect(page.locator('#nt-horo-name')).toHaveText('Aries');
  await page.locator('#nt-horo-signs [data-hz="leo"]').click();
  await expect(page.locator('#nt-horo-name')).toHaveText('Leo');
  await expect(page.locator('#nt-horo-mood')).toHaveText('Radiant');
  // Swipe right from Horoscope -> Music
  await page.mouse.move(220, 300); await page.mouse.down(); await page.mouse.move(760, 305); await page.mouse.up();
  await expect(page.locator('#nt-music')).toHaveClass(/active/);

  // Motion canvases, GitHub shortcut in Apps & Settings
  await slideUp(page);
  await page.locator('#nt-nav [data-nt="apps"]').click();
  await expect(page.locator('#nt-apps [data-nt-sc="github"]')).toBeVisible();
  await expect(page.locator('#nt-apps-bg')).toBeVisible();
  await slideUp(page);
  await page.locator('#nt-nav [data-nt="focus"]').click();
  await expect(page.locator('#nt-focus-orbit')).toBeVisible();
  await slideUp(page);
  await page.locator('#nt-nav [data-nt="settings"]').click();
  await expect(page.locator('#nt-open-gh')).toBeVisible();
});
