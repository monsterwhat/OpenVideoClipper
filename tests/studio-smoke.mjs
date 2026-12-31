// OVC Studio smoke test (Playwright). Adapted from Clipmint's tests/web-smoke.mjs
// (MIT, (c) 2026 Bennett Church) for OpenVideoClipper's server-side flow.
// Usage: node tests/studio-smoke.mjs [baseUrl] [chromium|firefox|webkit] [device]
//   e.g. node tests/studio-smoke.mjs http://localhost:9100 firefox
//        node tests/studio-smoke.mjs http://localhost:9100 firefox "iPhone 13"
// Firefox is a first-class target: the wrapped Studio routes Export to the server-side
// FFmpeg render in Firefox (or when WebCodecs is missing), and the native Studio render
// flow is browser-independent. Install browsers with `npx playwright install chromium firefox`.
// CI/owner-authorized only: do not run browser automation locally without explicit permission.
// Set SMOKE_SCREENSHOT_DIR to keep screenshots outside the repo.
import { chromium, firefox, webkit, devices } from 'playwright';
import path from 'node:path';
import fs from 'node:fs';
import os from 'node:os';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const base = (process.argv[2] || 'http://localhost:9100').replace(/\/$/, '');
const engine = process.argv[3] || 'chromium';
const device = process.argv[4];
const fixture = path.resolve(process.env.OVC_FIXTURE || path.join(__dirname, 'fixture.mp4'));
const subtitles = path.resolve(process.env.OVC_SUBTITLES || path.join(__dirname, 'fixture.srt'));
const shotDir = path.resolve(process.env.SMOKE_SCREENSHOT_DIR || __dirname);
fs.mkdirSync(shotDir, { recursive: true });
const shotPath = (name) => path.join(shotDir, 'studio-smoke-' + name + '.png');

const browser = await { chromium, firefox, webkit }[engine].launch(engine === 'chromium' ? { args: ['--autoplay-policy=no-user-gesture-required'] } : {});
const ctx = await browser.newContext(device ? { ...devices[device] } : { viewport: { width: 1400, height: 900 } });
const page = await ctx.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push('pageerror: ' + String(e)));
page.on('console', (m) => {
  if (m.type() === 'error') {
    const t = m.text();
    // Ignore resource failures for optional external tools (e.g. missing Ollama)
    if (/favicon|127\.0\.0\.1|localhost:11434|ollama/i.test(t)) return;
    errors.push('console: ' + t.slice(0, 300));
  }
});

let ok = false, why = '';
try {
  // 1. Finish first-run setup if shown
  await page.goto(base + '/', { waitUntil: 'load' });
  const setupForm = await page.$('form[action="/setup"]');
  if (setupForm) {
    const storage = path.join(os.tmpdir(), 'ovc-smoke-' + Date.now());
    fs.mkdirSync(storage, { recursive: true });
    const resp = await page.request.post(base + '/setup', {
      form: {
        storagePath: storage,
        ollamaUrl: 'http://127.0.0.1:11434',
        ollamaModel: 'qwen2.5',
        provider: 'faster-whisper',
        llmProvider: 'ollama'
      },
      maxRedirects: 0
    });
    if (!resp.ok() && resp.status() !== 303) throw new Error('setup POST failed: ' + resp.status());
    await page.goto(base + '/', { waitUntil: 'load' });
  }
  console.log('loaded', await page.title());

  // 2. Upload fixture + SRT subtitles (skips transcription)
  await page.goto(base + '/upload', { waitUntil: 'load' });
  await page.setInputFiles('#file-input', fixture);
  await page.setInputFiles('#subtitles-input', subtitles);
  await Promise.all([
    page.waitForURL(/\/job\/[0-9a-f-]{36}$/i, { timeout: 60000 }),
    page.click('#upload-btn')
  ]);
  const jobUrl = page.url();
  const jobId = jobUrl.split('/').pop();
  console.log('job created', jobId);

  // 3. Proceed from TRANSCRIPTION_REVIEW to AI analysis (LLM falls back to local scorer if unavailable)
  await page.waitForSelector('#proceed-to-review-btn', { state: 'visible', timeout: 30000 });
  await page.click('#proceed-to-review-btn');
  await page.waitForURL(/\/job\/[0-9a-f-]+\/suggestions$/i, { timeout: 60000 });
  await page.waitForSelector('.suggestion-card', { timeout: 180000 });
  const cards = await page.$$('.suggestion-card');
  console.log('suggestions:', cards.length);
  if (!cards.length) throw new Error('no suggestion cards rendered');

  // 4. Wrapped Studio boots from OVC job data
  await page.goto(base + '/job/' + jobId + '/studio', { waitUntil: 'load' });
  const frame = page.frameLocator('#studio-frame');
  await frame.locator('#results').waitFor({ state: 'visible', timeout: 30000 });
  await frame.locator('.clip').first().waitFor({ state: 'visible', timeout: 30000 });
  console.log('wrapped studio clips:', await frame.locator('.clip').count());
  await page.screenshot({ path: shotPath('wrapped') });

  // 5. Native Studio: edit + native FFmpeg render + download
  await page.goto(base + '/job/' + jobId + '/studio/native', { waitUntil: 'load' });
  await page.waitForSelector('#native-studio .ns-toolbar', { timeout: 30000 });
  await page.waitForSelector('#ns-clip-select', { state: 'visible', timeout: 30000 });
  if ((await page.locator('#ns-clip-select option').count()) < 1) throw new Error('native studio has no clip options');
  await page.click('#ns-tabs button[data-tab="elements"]');
  await page.waitForSelector('[data-bind="hookText"]', { timeout: 15000 });
  await page.fill('[data-bind="hookText"]', 'Smoke test hook');
  await page.waitForTimeout(1200); // debounced save
  await page.click('#ns-tabs button[data-tab="export"]');
  await page.click('#ns-render-btn');
  await page.waitForSelector('#ns-render-status .notification.is-success, #ns-render-status .notification.is-danger', { timeout: 300000 });
  const statusText = await page.textContent('#ns-render-status');
  console.log('native render:', statusText.replace(/\s+/g, ' ').trim().slice(0, 120));
  if (/is-danger|could not|failed/i.test(statusText)) throw new Error('native render failed: ' + statusText);
  const dl = await page.getAttribute('#ns-render-status a[href*="/download"]', 'href');
  if (!dl) throw new Error('native render produced no download link');
  const dlResp = await page.request.get(base + dl);
  if (!dlResp.ok()) throw new Error('download failed: ' + dlResp.status());
  console.log('render downloaded bytes:', (await dlResp.body()).length);
  await page.screenshot({ path: shotPath('native') });

  // 6. Existing pages still render
  for (const p of ['/job/' + jobId + '/timeline', '/job/' + jobId + '/moments', '/settings']) {
    const r = await page.request.get(base + p);
    if (!r.ok()) throw new Error(p + ' -> HTTP ' + r.status());
  }
  ok = true;
  why = 'PASS';
} catch (e) {
  why = String(e && e.message ? e.message : e).split('\n')[0];
  try { await page.screenshot({ path: shotPath('fail') }); } catch {}
}
console.log(ok ? 'PASS' : 'FAIL', engine, device || 'desktop', '-', why);
if (errors.length) console.log('page errors:', errors.slice(0, 12));
await browser.close();
process.exit(ok ? 0 : 1);
