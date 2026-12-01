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
async function exportTrack(id) {
  const page = await browser.newPage();
  await page.setViewport({ width: 1280, height: 720 });
  page.on('pageerror', e => console.log('[pageerror]', id, String(e).slice(0, 300)));
  try {
    // The game picks its track from ?level= (before localStorage "tt-level")
    await page.goto(URL + '?level=' + id, { waitUntil: 'domcontentloaded', timeout: 600000 });
    await page.waitForFunction(() => window.__G && window.__G.scene && window.__G.scene.children.length > 40 && window.__G.track,
      { timeout: 600000, polling: 1000 });
    await new Promise(r => setTimeout(r, 6000));
    const level = await page.evaluate(() => new URLSearchParams(location.search).get('level') + ' N=' + window.__G.track.N);
    const res = await page.evaluate(EXPORTER);
    fs.writeFileSync(path.join(OUT, id + '.ttscene'), Buffer.from(res.b64, 'base64'));
    console.log('exported', id, '(' + level + ')', JSON.stringify(res.info));
    return true;
  } catch (e) {
    console.log('FAILED', id, String(e).slice(0, 500));
    return false;
  } finally {
    await page.close();
  }
}

for (const id of TRACKS) {
  if (!(await exportTrack(id)) && !(await exportTrack(id))) failed++;
}
await browser.close();
if (failed === TRACKS.length) process.exit(1);
