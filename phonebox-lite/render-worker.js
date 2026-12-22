// Runs only on the Windows desktop. JSON lines over private pipes, never a remote browser endpoint.
const { chromium } = require('playwright');
const crypto = require('crypto');
const readline = require('readline');
const input = readline.createInterface({ input: process.stdin });
let browser, page, stopping = false, paused = false, chain = Promise.resolve(), lastTick = 0, lastHash = '', frameTimer = null;
function send(value) { process.stdout.write(JSON.stringify(value) + '\n'); }
async function frame(ack, force) {
  if (!page || stopping) return;
  const jpeg = await page.screenshot({ type: 'jpeg', quality: 88 });
  const hash = crypto.createHash('md5').update(jpeg).digest('hex');
  if (!force && !ack && hash === lastHash) {
    send({ type: 'heartbeat' });
    return;
  }
  lastHash = hash;
  const msg = { type: 'frame', ...page.viewportSize(), jpeg: jpeg.toString('base64') };
  if (ack) msg.ack = ack;
  send(msg);
}
async function stop() {
  stopping = true;
  if (frameTimer) { clearInterval(frameTimer); frameTimer = null; }
  if (browser) { try { await browser.close(); } catch (_) {} browser = null; }
  process.exit(0);
}
async function command(message) {
  if (message.type === 'start') {
    const launchOptions = {
      headless: true, viewport: { width: 1024, height: 600 }, deviceScaleFactor: 1 };
    if (process.env.PHONEBOX_CHROMIUM_PATH) launchOptions.executablePath = process.env.PHONEBOX_CHROMIUM_PATH;
    browser = await chromium.launchPersistentContext(message.profile, launchOptions);
    page = browser.pages()[0] || await browser.newPage();
    await page.addInitScript(key => localStorage.setItem('pbl-key', key), message.key);
    await page.goto(`http://127.0.0.1:${message.port}/desktop/`, { waitUntil: 'load', timeout: 20000 });
    await page.waitForFunction(() => window.dashboardReady === true);
    await frame(0, true);
    frameTimer = setInterval(async () => {
      if (stopping || paused || command.busy) return;
      const now = Date.now();
      let state = { fast: false, idleStatic: false };
      try {
        state = await page.evaluate(() => ({
          fast: Boolean(window.__fastFrames),
          idleStatic: Boolean(window.__idleStatic)
        }));
      } catch (_) {}
      const interval = state.fast ? 340 : state.idleStatic ? 2400 : 920;
      if (now - lastTick < interval) return;
      lastTick = now;
      command.busy = true;
      chain = chain.then(() => frame()).catch(fail).finally(() => { command.busy = false; });
    }, 170);
  } else if (message.type === 'pause') {
    const wasPaused = paused;
    paused = Boolean(message.paused);
    if (wasPaused && !paused && page) await frame(0, true);
  } else if (message.type === 'tap' && page) {
    await page.mouse.click(message.x, message.y);
    await frame(message.id, true);
  } else if (message.type === 'viewport' && page) {
    const size = page.viewportSize();
    if (size.width !== message.width || size.height !== message.height) {
      await page.setViewportSize({ width: message.width, height: message.height });
    }
    await frame(message.id, true);
  } else if (message.type === 'swipe' && page) {
    await page.evaluate(direction => window.dashboardSwipe(direction), message.direction);
    await frame(message.id, true);
  } else if (message.type === 'scroll' && page) {
    await page.evaluate(delta => window.dashboardScroll(delta), message.delta);
    await frame(message.id, true);
  } else if (message.type === 'text' && page) {
    await page.keyboard.insertText(message.text);
    await frame(message.id, true);
  } else if (message.type === 'key' && page) {
    await page.keyboard.press(message.key);
    await frame(message.id, true);
  } else if (message.type === 'stop') {
    await stop();
  }
}
function fail(error) { send({ type: 'error', message: String(error.message || error).slice(0, 200) }); }
input.on('line', line => {
  try {
    const message = JSON.parse(line);
    chain = chain.then(() => command(message)).catch(fail);
  } catch (error) { fail(error); }
});
input.on('close', () => { chain = chain.then(() => stop()).catch(() => stop()); });
