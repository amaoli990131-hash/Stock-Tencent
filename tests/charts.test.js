'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const js = path.join(__dirname, '../app/src/main/assets/charts.js');
require(js);
const {spark} = globalThis.Charts;
const bars = Array.from({length:120}, (_, k) => {
  const close = 100 + k;
  return [new Date(Date.UTC(2026, 0, k + 1)).toISOString().slice(0, 10),
    k % 2 ? close - 1 : close + 1, close, close + 2, close - 2, k * 3000];
});

test('Sparks use the net change over the input range, unique fill IDs and finite values', () => {
  const up = spark(bars, 73, 23), down = spark(bars.slice().reverse());
  const flat = spark([bars[0], bars[0]]);
  assert.match(up, /viewBox="0 0 73 23"/);
  assert.match(up, /#e34540/);
  assert.match(down, /#00956b/);
  assert.match(flat, /#758786/);
  assert.notEqual(up.match(/id="([^"]+)/)[1], down.match(/id="([^"]+)/)[1]);
  assert.doesNotMatch(up + down + flat, /NaN|undefined|Infinity/);
});
test('Incomplete data does not generate false or unsafe spark points', () => {
  assert.equal(spark(null), '');
  assert.equal(spark([]), '');
  assert.equal(spark([null, [], bars[1], [null, 0, NaN], [null, 1, null]]), '');
  const mixed = spark([bars[0], [0, 0, '<img>'], bars[1]], '"><img>', -2);
  assert.doesNotMatch(mixed, /NaN|undefined|Infinity|<img>/);
});

// Set CHART_CHROME to a local Chromium binary and make playwright available
// for interactive rendering tests. Zero dependencies are needed by the app.
let chromium;
try { ({chromium} = require('playwright')); } catch {}
test('Mobile rendering, pointer inspection, chart modes, MA and MACD', {
  skip: !chromium || !process.env.CHART_CHROME ? 'Set CHART_CHROME and install Playwright to run browser checks' : false
}, async t => {
  const browser = await chromium.launch({executablePath: process.env.CHART_CHROME, headless: true});
  t.after(() => browser.close());
  const page = await browser.newPage({viewport: {width: 320, height: 640}, hasTouch: true, isMobile: true});
  const issues = [];
  page.on('pageerror', e => issues.push(e.message));
  page.on('console', e => { if (e.type() === 'error') issues.push(e.text()); });
  await page.setContent('<meta name="viewport" content="width=device-width"><div style="width:256px" id="chart"></div>');
  await page.addScriptTag({path:js});
  const mount = input => page.evaluate(data => {
    window.disposeChart = Charts.mount(document.querySelector('#chart'), data);
  }, input);
  const read = sel => page.locator(sel).textContent();
  await mount(bars);
  assert.match(await read('.idc-day'), /2026-04-30/);
  assert.equal(await read('.idc-avg'), 'MA5 217.00MA10 214.50MA20 209.50');
  assert.equal(await page.locator('svg:first-of-type rect').count(), 60);
  assert.equal(await page.locator('svg:last-of-type rect').count(), 60);
  await page.tap('[data-period="20"]');
  assert.equal(await page.locator('svg:first-of-type rect').count(), 20);
  const box = await page.locator('svg:first-of-type').boundingBox();
  await page.touchscreen.tap(box.x + 10, box.y + box.height / 2);
  assert.match(await read('.idc-day'), new RegExp(bars[100][0]));
  assert.equal(await page.locator('.idc-cursor path').count(), 2);
  await page.tap('[data-reset]');
  assert.equal(await page.locator('.idc-cursor path').count(), 0);
  await page.tap('[data-period="120"]');
  await page.tap('[data-chart="line"]');
  assert.equal(await page.locator('svg:first-of-type rect').count(), 0);
  await page.tap('[data-indicator="macd"]');
  assert.match(await read('.idc-values'), /DIF 6\.99\dDEA 6\.99\d/);
  assert.equal(await page.locator('svg:last-of-type rect').count(), 119);
  await page.mouse.move(box.x + 64, box.y + 30);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width, box.y + 50, {steps: 8});
  await page.mouse.up();
  assert.match(await read('.idc-day'), /2026-04-30/);
  const size = await page.locator('.idc').evaluate(el => [el.clientWidth, el.scrollWidth]);
  assert.deepEqual(size, [256, 256]);
  await mount([['2026-09-01', null, 1.234, null, null, null], ['<img>', 8, 8, 8, 8, 99]]);
  assert.match(await read('.idc-ohlc'), /收1\.234/);
  assert.match(await read('.idc-avg'), /MA5 —/);
  assert.match(await read('.idc-graph:last-of-type'), /暂无成交量/);
  assert.equal(await page.isDisabled('[data-chart="k"]'), true);
  assert.doesNotMatch(await page.content(), /NaN|Infinity|<img>/);
  await mount([null, [null, null, null]]);
  assert.match(await read('.idc-empty'), /暂无可用/);
  await mount(bars);
  await page.evaluate(() => window.disposeChart());
  assert.equal(await page.locator('.idc').count(), 0);
  assert.deepEqual(issues, []);
});
