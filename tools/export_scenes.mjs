// Exports the scenery of every track from the web version into app/src/main/assets/scenes/<id>.ttscene.
// Run by .github/workflows/scenes.yml (headless Chrome with SwiftShader WebGL).
import puppeteer from 'puppeteer';
import fs from 'fs';
import path from 'path';
import { fileURLToPath } from 'url';

const here = path.dirname(fileURLToPath(import.meta.url));
const OUT = path.resolve(here, '..', 'app', 'src', 'main', 'assets', 'scenes');
const EXPORTER = fs.readFileSync(path.join(here, 'scene_exporter.js'), 'utf8');
const URL = 'https://turbo-tails.vercel.app/';
const TRACKS = (process.env.TRACKS || 'beach,jungle,volcano,sky').split(',');

fs.mkdirSync(OUT, { recursive: true });
const browser = await puppeteer.launch({
  headless: 'new',
  protocolTimeout: 600000,
  args: ['--no-sandbox', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--ignore-gpu-blocklist',
         '--enable-webgl', '--window-size=1280,720', '--autoplay-policy=no-user-gesture-required'],
});
let failed = 0;
for (const id of TRACKS) {
  const page = await browser.newPage();
  await page.setViewport({ width: 1280, height: 720 });
  page.on('pageerror', e => console.log('[pageerror]', id, String(e).slice(0, 300)));
  try {
    await page.goto(URL, { waitUntil: 'load', timeout: 300000 });
    await page.evaluate(t => localStorage.setItem('tt-level', t), id);
    await page.reload({ waitUntil: 'load', timeout: 300000 });
    await page.waitForFunction(() => window.__G && window.__G.scene && window.__G.scene.children.length > 40 && window.__G.track,
      { timeout: 300000, polling: 1000 });
    await new Promise(r => setTimeout(r, 6000));
    const level = await page.evaluate(() => localStorage.getItem('tt-level'));
    const res = await page.evaluate(EXPORTER);
    const file = path.join(OUT, id + '.ttscene');
    fs.writeFileSync(file, Buffer.from(res.b64, 'base64'));
    console.log('exported', id, '(level ' + level + ')', JSON.stringify(res.info));
  } catch (e) {
    failed++;
    console.log('FAILED', id, String(e).slice(0, 500));
  }
  await page.close();
}
await browser.close();
if (failed === TRACKS.length) process.exit(1);
