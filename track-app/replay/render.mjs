// Renders an Axiom replay to MP4 with headless Chrome (needs puppeteer-core and a local Chrome).
// Serve this folder first (python3 -m http.server 8765), then: [DATA=samples/x.json] node render.mjs OUT.mp4 CAMERA FOCUS FROM TO [FPS]
// FROM/TO: replay seconds, or "best" for the focus racer's best lap (+1 s either side).
import puppeteer from 'puppeteer-core';
import { writeFileSync } from 'fs';
const [out, camera = 'chase', focus = '0', from = 'best', to = 'best', fps = '60'] = process.argv.slice(2);
const browser = await puppeteer.launch({
  executablePath: process.env.CHROME || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  headless: 'new', args: ['--ignore-gpu-blocklist', '--enable-gpu', '--use-angle=metal', '--window-size=1920,1080'],
  defaultViewport: { width: 1920, height: 1080 },
});
const page = await browser.newPage();
page.on('console', (m) => { const s = m.text(); if (/progress|error|warn/i.test(s)) console.log('[page]', s); });
page.on('pageerror', (e) => console.log('[page error]', e.message));
await page.goto(`http://127.0.0.1:8765/index.html?data=${process.env.DATA || 'samples/saturday-sprint.json'}&camera=${camera}&autoplay=0`, { waitUntil: 'networkidle0', timeout: 120000 });
await page.waitForFunction(() => document.body.classList.contains('ready') && window.axiom, { timeout: 120000 });
const info = await page.evaluate(() => ({ webgl: (() => { const g = document.createElement('canvas').getContext('webgl2'); const x = g && g.getExtension('WEBGL_debug_renderer_info'); return x ? g.getParameter(x.UNMASKED_RENDERER_WEBGL) : String(!!g); })(), enc: typeof VideoEncoder }));
console.log('renderer:', info.webgl, '| VideoEncoder:', info.enc);
const t0 = Date.now();
const n = await page.evaluate(async (camera, focus, from, to, fps) => {
  window.axiom.focus(+focus); window.axiom.setCamera(camera);
  const r = window.axiom.data.racers[+focus];
  const a = from === 'best' ? r.bestLap.start - 1 : +from, b = to === 'best' ? r.bestLap.start + r.bestLap.time + 1 : +to;
  await new Promise((res) => setTimeout(res, 3500));          // let the intro fly-in finish
  let last = -1;
  const blob = await window.axiom.exportVideo(a, b, +fps, (p) => { const q = Math.floor(p * 20); if (q !== last) { last = q; console.log(`progress ${Math.round(p * 100)}%`); } });
  window.__mp4 = new Uint8Array(await blob.arrayBuffer());
  return window.__mp4.length;
}, camera, focus, from, to, fps);
const chunks = [];
for (let i = 0; i < n; i += 4 << 20) {
  const b64 = await page.evaluate((i) => { const s = window.__mp4.subarray(i, i + (4 << 20)); let x = ''; for (let k = 0; k < s.length; k += 0x8000) x += String.fromCharCode(...s.subarray(k, k + 0x8000)); return btoa(x); }, i);
  chunks.push(Buffer.from(b64, 'base64'));
}
writeFileSync(out, Buffer.concat(chunks));
console.log(`wrote ${out}: ${(n / 1e6).toFixed(1)} MB in ${((Date.now() - t0) / 1000).toFixed(0)} s`);
await browser.close();
