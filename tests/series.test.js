'use strict';

// Node 18+. Run "node --test tests/series.test.js" with or without history.gz.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {Readable} = require('node:stream');
const {createGunzip} = require('node:zlib');
const assets = path.resolve(__dirname, '../app/src/main/assets');
const script = filename => new Function('globalThis', fs.readFileSync(path.join(assets, filename), 'utf8'));
const engine = script('engine.js'), series = script('series.js');

function start(fetch, indexedDB) {
  const root = {fetch, indexedDB};
  engine(root);
  series(root);
  return root.Series;
}
function json(obj) {
  return new Response(JSON.stringify(obj), {headers:{'Content-Type':'application/json'}});
}
// Only the IndexedDB operations used by Series. Each transaction completes
// asynchronously, and reads and writes clone the typed arrays.
function memoryDB() {
  const store = new Map();
  return {open() {
    const req = {result: {transaction() {
      const tx = {
        objectStore() {
          return {
            put(value, key) { store.set(key, structuredClone(value)); },
            get(key) {
              const q = {result:structuredClone(store.get(key))};
              queueMicrotask(() => q.onsuccess());
              return q;
            }
          };
        }
      };
      setImmediate(() => tx.oncomplete());
      return tx;
    }}};
    queueMicrotask(() => req.onsuccess());
    return req;
  }};
}
const a = 'sh600519', b = 'sz000001';
const bar = (date, close, v=340) => [date, close, close, close + 1, close - 1, v];
const daily = (date, close, prev) => [...bar(date, close), prev];
function quote(id, date, price, prev) {
  return {id, price, prev, open:price, high:price+1, low:price-1, time:date.replace(/-/g,'')+'100000', volume:127};
}
test('same day replacement, immutable arrays, date and quote filtering', async () => {
  let calls = 0;
  const s = start(async url => {
    ++calls;
    assert.equal(url, '/series');
    return json({date:'2026-12-29',data:{[a]:[bar('2026-12-28',100),bar('2026-12-29',101)]}});
  });
  await s.prepare([a], '2026-12-29');
  const q = quote(a,'2026-12-29',82,80);
  const out = s.current([q,{...q,price:81,time:'20261229095500'},quote(b,'2026-12-29',51,50)]);
  assert.deepEqual(Object.keys(out),[a]);
  assert.equal(out[a][0][2],80);
  assert.ok(Math.abs(out[a][0][3]-80.8)<1e-8);
  assert.deepEqual(out[a][1],bar('2026-12-29',82,127));
  out[a][0][2] = 900;
  q.price = 100;
  assert.equal(out[a][0][2],80);
  assert.equal(out[a][1][2],82);
  assert.deepEqual(s.current([quote(a,'2026-12-28',54,60),{...q,volume:0}]),{});
  await s.prepare([a], '2026-12-30');
  const next = s.current([quote(a,'2026-12-30',98,101)])[a];
  assert.equal(next[0][2],100);
  assert.equal(next[1][2],101);
  assert.equal(calls,1);
});
test('missing sessions, ex-dates, suspensions and cache survive reloading', async () => {
  const db = memoryDB();
  const urls = [];
  const s = start(async url => {
    urls.push(url);
    if (url === '/series') return json({date:'2026-12-29',data:{
      [a]:[bar('2026-12-29',100)], [b]:[bar('2026-12-28',20)]
    }});
    return json({data:{[a]:[daily('2026-12-30',82,80),daily('2026-12-31',40,41)], [b]:[]},received:2});
  }, db);
  // Jan 1 is a holiday, Jan 2 and Jan 3 are a weekend.
  const target = '2027-01-04';
  const notes = [];
  await s.prepare([a,b],target,msg=>notes.push(msg));
  assert.equal(urls[1],'/daily?ids=sh600519,sz000001&from=2026-12-29&to=2026-12-31');
  assert.ok(notes.some(x=>x.includes('补齐')));
  const quotes = [quote(a,target,42,40),quote(b,target,19,20)];
  const out = s.current(quotes);
  assert.deepEqual(out[a].map(x=>x[2]),[40,41,40,42]);
  assert.deepEqual(out[b].map(x=>x[0]),['2026-12-28',target]);
  await s.prepare([b,a],target);
  assert.equal(urls.length,2);
  const reloaded = start(async () => {throw new Error('unexpected network');},db);
  await reloaded.prepare([a,b],target);
  assert.deepEqual(reloaded.current(quotes)[a],out[a]);
});
test('no package builds the preceding 365 days and resumes a partial batch', async () => {
  const db = memoryDB();
  const ids = Array.from({length:11},(_,i)=>'sh'+(600000+i));
  const urls = [];
  const market = {};
  engine(market);
  const year = [];
  for (let ms=Date.parse('2025-12-29T02:00Z');ms<=Date.parse('2026-12-28T02:00Z');ms+=86400000) {
    if (market.Engine.isTrading(ms)) year.push(daily(new Date(ms).toISOString().slice(0,10),9,9));
  }
  let incomplete = true;
  const fetch = async url => {
    if (url === '/series') return new Response('missing',{status:404});
    const params = new URL(url,'https://test.invalid').searchParams;
    const part = params.get('ids').split(',');
    assert.equal(params.get('from'),'2025-12-28');
    assert.equal(params.get('to'),'2026-12-28');
    assert.ok(part.length <= 9);
    urls.push(part.slice());
    if (incomplete) {
      part.pop();
      incomplete = false;
    }
    const data = Object.fromEntries(part.map((id,i)=>[id,i===0 ? [] : year]));
    return json({data,received:part.length});
  };
  const s = start(fetch,db);
  await assert.rejects(s.prepare(ids,'2026-12-29'),/未补齐/);
  assert.throws(()=>s.current([]),/准备/);
  const s2 = start(fetch,db);
  await s2.prepare(ids,'2026-12-29');
  assert.deepEqual(urls,[ids.slice(0,9),ids.slice(8)]);
  const result = s2.current(ids.map(id=>quote(id,'2026-12-29',11,9)));
  assert.equal(result[ids[0]].length,1);
  assert.equal(result[ids[1]].length,year.length+1);
});
test('invalid or missing data never advances the affected ticker', async () => {
  let bad = true;
  const s = start(async url => {
    if (url === '/series') return json({date:'2026-12-28',data:{[a]:[bar('2026-12-28',20)]}});
    return json({received:1,data:{[a]:[daily('2026-12-29',23,bad?0:20)]}});
  });
  await assert.rejects(s.prepare([a],'2026-12-30'),/未补齐/);
  bad = false;
  await s.prepare([a],'2026-12-30');
  assert.equal(s.current([quote(a,'2026-12-30',24,23)])[a].length,3);
  await assert.rejects(s.prepare(['sh689009'],'2026-12-30'),/无效/);
  await assert.rejects(s.prepare([a],'2026-02-29'),/无效/);
});
test('incomplete trading dates across the market must not be cached as suspensions', async () => {
  const ids = Array.from({length:12},(_,i)=>'sh'+(600000+i));
  const s = start(async url=>{
    const data = Object.fromEntries(ids.map(id=>[id,url==='/series' ?
      [bar('2026-12-25',10)] : [daily('2026-12-29',11,10)]]));
    return json(url==='/series' ? {date:'2026-12-25',data} : {data,received:ids.length});
  });
  await assert.rejects(s.prepare(ids,'2026-12-30'),/2026-12-28/);
});
test('new listings do not need invented pre-listing bars', async () => {
  const ids = Array.from({length:9},(_,i)=>'sh'+(688001+i));
  const s = start(async url=>{
    if (url === '/series') throw new Error('no bundle');
    const data = Object.fromEntries(ids.map((id,i)=>[id,i===0 ? [] : [daily('2026-12-28',11,10)]]));
    return json({data,received:ids.length});
  });
  await s.prepare(ids,'2026-12-29');
  const view = s.current(ids.map(id=>quote(id,'2026-12-29',12,11)));
  assert.equal(view[ids[0]].length,1);
  assert.equal(view[ids[1]].length,2);
});
const filename = path.join(assets,'history.gz');
test('stream the real gzip without a full JSON.parse, then reuse it', {skip:!fs.existsSync(filename)}, async t => {
  const ids = Object.keys(JSON.parse(fs.readFileSync(path.join(assets,'universe.json'))).stocks);
  let calls = 0;
  const s = start(async url => {
    calls++;
    if (url !== '/series') throw new Error('unexpected delta');
    return new Response(Readable.toWeb(fs.createReadStream(filename).pipe(createGunzip())));
  });
  const header = await new Promise((resolve,reject) => {
    const gz = fs.createReadStream(filename).pipe(createGunzip());
    gz.once('data',data=>{
      resolve(JSON.parse(data.toString('utf8').split('\n')[0]+'}}').date);
      gz.destroy();
    });
    gz.on('error',reject);
  });
  const startTime = Date.now();
  await s.prepare(ids,header);
  const loaded = Date.now();
  await s.prepare(ids,header);
  assert.equal(calls,1);
  const view = s.current(ids.map(id=>quote(id,header,22,21)));
  assert.equal(Object.keys(view).length,ids.length);
  let count = 0;
  for (const id of ids) {
    const bars = view[id];
    assert.ok(bars.length >= 1 && bars.length <= 260);
    assert.equal(bars[bars.length-1][0],header);
    count += bars.length;
  }
  assert.ok(count > ids.length * 220);
  t.diagnostic('stream '+(loaded-startTime)+' ms, materialize '+(Date.now()-loaded)+' ms, '+count+' candles');
});

// Optional integration test. Set SERIES_CHROME to the Chrome executable and
// make 'playwright' available to Node. All data is served from loopback only.
if (process.env.SERIES_CHROME) test('real Chromium IndexedDB persists a completed batch across reloads', async t => {
  const {chromium} = require('playwright');
  const {createServer} = require('node:http');
  let requests = 0;
  const server = createServer((req,res)=>{
    const url = new URL(req.url,'http://localhost');
    if (url.pathname === '/') {
      res.setHeader('Content-Type','text/html');
      res.end('<script src="/engine.js"></script><script src="/series.js"></script>');
    } else if (['/series.js','/engine.js'].includes(url.pathname)) {
      res.setHeader('Content-Type','text/javascript');
      res.end(fs.readFileSync(path.join(assets,url.pathname.slice(1))));
    } else if (url.pathname === '/daily') {
      requests++;
      res.end(JSON.stringify({data:{[a]:[daily('2026-12-30',123,100)]},received:1}));
    } else if (url.pathname === '/series' && fs.existsSync(filename)) {
      requests++;
      fs.createReadStream(filename).pipe(createGunzip()).pipe(res);
    } else {
      res.statusCode=404;
      res.end();
    }
  });
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  t.after(()=>server.close());
  const browser = await chromium.launch({headless:true,executablePath:process.env.SERIES_CHROME});
  t.after(()=>browser.close());
  const page = await browser.newPage();
  await page.goto('http://127.0.0.1:'+server.address().port);
  const run = () => page.evaluate(async q=>{
    await Series.prepare([q.id],'2026-12-31');
    const bars = Series.current([q])[q.id];
    return bars.slice(-2).map(x=>x[2]);
  },quote(a,'2026-12-31',127,123));
  assert.deepEqual(await run(),[123,127]);
  const original = requests;
  await page.reload();
  assert.deepEqual(await run(),[123,127]);
  assert.equal(requests,original);
});
