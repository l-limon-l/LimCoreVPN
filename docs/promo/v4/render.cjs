// Renders index.html frame by frame through headless Chrome and pipes the frames to ffmpeg.
// usage: node render.cjs [--vertical] [--fps 60] [--out file.mp4] [--stills 1,5.5,12.3] [--from 0 --to 25]
// env: PUPPETEER_PATH (puppeteer-core module dir), CHROME (chrome.exe path)
const path = require('path');
const { spawn } = require('child_process');
const puppeteer = require(process.env.PUPPETEER_PATH || 'puppeteer-core');

const argv = process.argv.slice(2);
const arg = (k, d) => { const i = argv.indexOf('--' + k); return i < 0 ? d : (argv[i + 1] ?? true); };
const vertical = argv.includes('--vertical');
const fps = Number(arg('fps', 60));
const W = vertical ? 1080 : 1920, H = vertical ? 1920 : 1080;
const stills = arg('stills', null);
const from = Number(arg('from', 0)); let to = Number(arg('to', 0));
const out = arg('out', vertical ? 'video-vertical.mp4' : 'video.mp4');
const sub = Number(arg('sub', 1)); // sub-frames per frame for motion blur (blended by ffmpeg)

(async () => {
  const browser = await puppeteer.launch({
    executablePath: process.env.CHROME || 'C:/Program Files/Google/Chrome/Application/chrome.exe',
    headless: 'new',
    args: ['--allow-file-access-from-files', '--force-color-profile=srgb', '--hide-scrollbars', '--font-render-hinting=none'],
  });
  const page = await browser.newPage();
  await page.setViewport({ width: W, height: H, deviceScaleFactor: 1 });
  page.on('pageerror', e => console.error('PAGE ERROR', e.message));
  page.on('console', m => { if (m.type() === 'error') console.error('console:', m.text()); });
  const url = 'file:///' + path.resolve(__dirname, 'index.html').replace(/\\/g, '/') + (vertical ? '?v=1' : arg('probe', null) ? '?probe=' + arg('probe') : '');
  await page.goto(url, { waitUntil: 'networkidle0' });
  await page.evaluate(() => window.ready);
  if (!to) to = await page.evaluate(() => window.DUR);

  if (stills) {
    for (const s of String(stills).split(',')) {
      const t = Number(s);
      await page.evaluate(t => window.render(t), t);
      const f = `still-${vertical ? 'v-' : ''}${t.toFixed(2)}.png`;
      await page.screenshot({ path: path.join(arg('dir', '.'), f), clip: { x: 0, y: 0, width: W, height: H } });
      console.log(f);
    }
    await browser.close();
    return;
  }

  const rate = fps * sub;
  const ff = spawn('ffmpeg', ['-y', '-v', 'error', '-f', 'image2pipe', '-framerate', String(rate), '-c:v', 'mjpeg', '-i', '-',
    ...(sub > 1 ? ['-vf', `tmix=frames=${sub}:weights=${'1 '.repeat(sub).trim()},fps=${fps}`] : []),
    '-c:v', 'libx264', '-preset', 'slow', '-crf', '14', '-pix_fmt', 'yuv420p', '-r', String(fps), out], { stdio: ['pipe', 'inherit', 'inherit'] });
  const n = Math.round((to - from) * rate);
  const t0 = Date.now();
  for (let i = 0; i < n; i++) {
    const t = from + i / rate;
    await page.evaluate(t => window.render(t), t);
    const buf = await page.screenshot({ type: 'jpeg', quality: 98, clip: { x: 0, y: 0, width: W, height: H }, optimizeForSpeed: true });
    if (!ff.stdin.write(buf)) await new Promise(r => ff.stdin.once('drain', r));
    if (i % 60 === 0) process.stdout.write(`\r${i}/${n} ${((Date.now() - t0) / 1000).toFixed(0)}s`);
  }
  ff.stdin.end();
  await new Promise(r => ff.on('close', r));
  await browser.close();
  console.log(`\ndone ${out}`);
})();
