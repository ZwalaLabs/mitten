#!/usr/bin/env node
// Renders the share images (public/og.png and, for /oss, public/og-oss.png, 1200x630) with headless Chrome, then shrinks it with pngquant.
// Usage: node scripts/og.mjs   (from site/, after pnpm install; set CHROME to use a Chrome or Chromium binary not found below)
import { execFileSync } from 'node:child_process';
import { existsSync, mkdtempSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const site = fileURLToPath(new URL('..', import.meta.url));
const font = pathToFileURL(join(site, 'node_modules/@fontsource-variable/figtree/files/figtree-latin-wght-normal.woff2'));

const chrome = [
  process.env.CHROME,
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  '/Applications/Chromium.app/Contents/MacOS/Chromium',
  '/usr/bin/google-chrome',
  '/usr/bin/chromium',
].find((p) => p && existsSync(p));
if (!chrome) throw new Error('No Chrome found. Set CHROME to a Chrome or Chromium binary.');

// The idle face from src/components/Mitten.astro.
const mitten = `<svg viewBox="0 0 120 120" width="64" height="64" aria-hidden="true">
  <path fill="#ff6a3d" d="M60 14C92 14 106 32 106 62C106 92 90 106 60 106C30 106 14 92 14 62C14 32 28 14 60 14Z"/>
  <circle fill="#ffb199" cx="35" cy="72" r="6"/><circle fill="#ffb199" cx="85" cy="72" r="6"/>
  <ellipse fill="#1e1c19" cx="46" cy="58" rx="5" ry="7"/><ellipse fill="#1e1c19" cx="74" cy="58" rx="5" ry="7"/>
  <path d="M54 73Q60 80 66 73" fill="none" stroke="#1e1c19" stroke-width="3.2" stroke-linecap="round"/>
</svg>`;

const githubMark = 'M8 0a8 8 0 0 0-2.53 15.59c.4.07.55-.17.55-.38v-1.33c-2.23.48-2.7-1.07-2.7-1.07-.36-.92-.89-1.17-.89-1.17-.73-.5.06-.49.06-.49.8.06 1.23.83 1.23.83.71 1.22 1.87.87 2.33.66.07-.52.28-.87.5-1.07-1.78-.2-3.64-.89-3.64-3.95 0-.87.31-1.59.82-2.15-.08-.2-.36-1.02.08-2.12 0 0 .67-.21 2.2.82a7.6 7.6 0 0 1 4 0c1.53-1.04 2.2-.82 2.2-.82.44 1.1.16 1.92.08 2.12.51.56.82 1.27.82 2.15 0 3.07-1.87 3.75-3.65 3.95.29.25.54.73.54 1.48v2.2c0 .21.15.46.55.38A8 8 0 0 0 8 0Z';

const underline = '<svg viewBox="0 0 300 20" preserveAspectRatio="none"><path d="M3 14C60 6 150 4 297 9"/></svg>';
const images = {
  'og.png': `<h1>a <span class="mark">CRM${underline}</span> that lives<br>on your phone.</h1>`,
  'og-oss.png': `<h1>mitten is <span class="mark">open source${underline}</span>.</h1>
    <p class="line"><svg viewBox="0 0 16 16"><path fill="#1e1c19" d="${githubMark}"/></svg>github.com/ZwalaLabs/mitten <span class="dot">·</span> AGPL-3.0</p>`,
};

const html = (words) => `<!doctype html>
<html><head><meta charset="utf-8"><style>
  @font-face { font-family: Figtree; src: url('${font}') format('woff2'); font-weight: 300 900; }
  * { margin: 0; box-sizing: border-box; }
  html, body { width: 1200px; height: 630px; overflow: hidden; }
  body {
    position: relative; font-family: Figtree, sans-serif; color: #1e1c19;
    background:
      radial-gradient(640px 520px at 4% 0%, #c4c5f7 25%, rgb(196 197 247 / 0) 100%),
      radial-gradient(620px 360px at 52% 38%, #f6cdd6 0%, rgb(246 205 214 / 0) 100%),
      radial-gradient(720px 520px at 100% 100%, #ffb092 30%, rgb(255 176 146 / 0) 100%),
      radial-gradient(520px 320px at 100% 48%, #fdd8cc 0%, rgb(253 216 204 / 0) 100%),
      #fcf1ef;
  }
  main { position: absolute; left: 100px; right: 100px; top: 168px; display: grid; gap: 40px; }
  .brand { display: flex; align-items: center; gap: 14px; font-size: 34px; font-weight: 600; letter-spacing: -0.04em; }
  h1 { font-size: 104px; line-height: 1; letter-spacing: -0.04em; font-weight: 600; }
  .mark { position: relative; display: inline-block; }
  .mark svg { position: absolute; left: 0; bottom: -0.1em; width: 100%; height: 0.2em; overflow: visible; z-index: -1; }
  .mark path { fill: none; stroke: #ff6a3d; stroke-width: 8; stroke-linecap: round; vector-effect: non-scaling-stroke; }
  .line { display: flex; align-items: center; gap: 14px; margin-top: 12px; font-size: 32px; font-weight: 500; color: #645d54; letter-spacing: -0.01em; }
  .line svg { width: 30px; height: 30px; }
  .dot { color: #a39a8f; }
</style></head><body>
  <main>
    <div class="brand">${mitten}<span>mitten</span></div>
    ${words}
  </main>
</body></html>`;

for (const [name, words] of Object.entries(images)) {
  const out = join(site, 'public', name);
  const dir = mkdtempSync(join(tmpdir(), 'mitten-og-'));
  try {
    const page = join(dir, 'og.html');
    writeFileSync(page, html(words));
    execFileSync(chrome, [
      '--headless=new', '--disable-gpu', '--hide-scrollbars', '--force-device-scale-factor=1',
      '--window-size=1200,630', '--virtual-time-budget=2000', `--user-data-dir=${join(dir, 'profile')}`,
      `--screenshot=${out}`, pathToFileURL(page).href,
    ], { stdio: 'ignore' });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }

  try {
    execFileSync('pngquant', ['--force', '--skip-if-larger', '--quality=80-95', '--output', out, out]);
  } catch {
    console.warn(`pngquant missing or skipped; ${name} is unquantized.`);
  }
  console.log(`${out} ${Math.round(statSync(out).size / 1024)} KB`);
}
