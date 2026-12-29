// Complete historical sessions are cached independently of today's live quote.
(function (root) {
  'use strict';
  const DAY = 86400000, LIMIT = 260, WIDTH = 6;
  const ticker = /^(?:sh(?:60[0135]|688)|sz(?:00[0123]|30[012]))\d{3}$/;
  const history = new Map(), dates = new Map(), labels = new Map();
  let dbPromise, packageTried = false, ready = null, pending = Promise.resolve();
  const positive = n => Number.isFinite(n) && n > 0;
  function day(text) {
    if (dates.has(text)) return dates.get(text);
    if (typeof text !== 'string' || !/^20\d\d-\d\d-\d\d$/.test(text)) return NaN;
    const ms = Date.parse(text + 'T00:00:00Z');
    if (!Number.isFinite(ms) || new Date(ms).toISOString().slice(0, 10) !== text) return NaN;
    const n = ms / DAY;
    dates.set(text, n);
    labels.set(n, text);
    return n;
  }
  function iso(n) {
    if (!labels.has(n)) labels.set(n, new Date(n * DAY).toISOString().slice(0, 10));
    return labels.get(n);
  }
  function trading(n) {
    return root.Engine && root.Engine.isTrading
      ? root.Engine.isTrading(n * DAY + 2 * 3600000)  // 10:00 in Shanghai
      : new Date(n * DAY).getUTCDay() % 6 !== 0;
  }
  function valid(o, c, h, l, v) {
    return positive(o) && positive(c) && positive(h) && positive(l) && positive(v)
      && l <= Math.min(o, c) && h >= Math.max(o, c);
  }

  // A Float64Array avoids keeping 1.35 million nested JS arrays and duplicate
  // date strings in the WebView. Each row is day number, O, C, H, L, lots.
  function bundled(rows, until) {
    if (!Array.isArray(rows) || !rows.length || rows.length > LIMIT) return null;
    const a = new Float64Array(rows.length * WIDTH);
    let index = 0, last = 0;
    for (const r of rows) {
      if (!Array.isArray(r) || r.length < WIDTH) return null;
      const stamp = day(r[0]);
      if (!(stamp > last && stamp <= until) || !valid(r[1], r[2], r[3], r[4], r[5])) return null;
      a[index++] = last = stamp;
      for (let j = 1; j < WIDTH; j++) a[index++] = r[j];
    }
    return {until, a};
  }
  function database() {
    if (!dbPromise) dbPromise = new Promise(resolve => {
      if (!root.indexedDB) return resolve(null);
      const req = root.indexedDB.open('investdesk-daily', 1);
      req.onupgradeneeded = () => req.result.createObjectStore('bars');
      req.onsuccess = () => resolve(req.result);
      req.onerror = req.onblocked = () => resolve(null);
    }).catch(() => null);
    return dbPromise;
  }
  async function storage(ids, write) {
    const db = await database();
    if (!db || !ids.length) return;
    try {
      await new Promise((resolve, reject) => {
        const tx = db.transaction('bars', write ? 'readwrite' : 'readonly');
        const table = tx.objectStore('bars');
        tx.oncomplete = resolve;
        tx.onabort = tx.onerror = reject;
        for (const id of ids) {
          if (write) table.put(history.get(id), id);
          else {
            const query = table.get(id);
            query.onsuccess = () => {
              const record = query.result;
              if (!record || !Number.isInteger(record.until) || !(record.a instanceof Float64Array)
                  || record.a.length % WIDTH || record.a.length > WIDTH * LIMIT) return;
              let last = 0;
              const a = record.a;
              for (let i = 0; i < a.length; i += WIDTH) {
                if (!(Number.isInteger(a[i]) && a[i] > last && a[i] <= record.until)
                    || !valid(a[i+1], a[i+2], a[i+3], a[i+4], a[i+5])) return;
                last = a[i];
              }
              history.set(id, record);
            };
          }
        }
      });
    } catch (_) {
      // A disabled or full IndexedDB must not invalidate a complete memory snapshot.
    }
  }
  async function loadPackage() {
    const response = await root.fetch('/series');
    if (response.ok === false) throw new Error('没有内置日线');
    const entries = new Map();
    let until;
    function ingest(data) {
      if (!Number.isInteger(until) || !data || typeof data !== 'object') throw new Error('无效日线');
      for (const id of Object.keys(data)) {
        const current = history.get(id);
        if (!ticker.test(id) || (current && current.until >= until)) continue;
        const record = bundled(data[id], until);
        if (record) entries.set(id, record);
      }
    }
    // history.py emits a header, one complete member per line, then "}}".
    // Stream it so no 60 MB source string or giant intermediate object is retained.
    if (response.body && response.body.getReader && typeof TextDecoder === 'function') {
      const reader = response.body.getReader(), decoder = new TextDecoder();
      let text = '', header = false, closed = false;
      function consume(line) {
        line = line.trim();
        if (!line) return;
        if (!header) {
          const head = /^\{\s*"date"\s*:\s*"([^"]+)"\s*,\s*"data"\s*:\s*\{$/.exec(line);
          if (head) until = day(head[1]);
          else {
            const obj = JSON.parse(line);
            until = day(obj.date);
            ingest(obj.data);
            closed = true;
          }
          header = true;
        } else if (line === '}}') closed = true;
        else ingest(JSON.parse('{' + line.replace(/,$/, '') + '}'));
      }
      try {
        for (;;) {
          const chunk = await reader.read();
          if (chunk.done) break;
          text += decoder.decode(chunk.value, {stream:true});
          let at;
          while ((at = text.indexOf('\n')) >= 0) {
            consume(text.slice(0, at));
            text = text.slice(at + 1);
          }
        }
        consume(text + decoder.decode());
        if (!closed) throw new Error('内置日线不完整');
      } finally {
        if (reader.releaseLock) reader.releaseLock();
      }
    } else {
      const obj = await response.json();
      until = day(obj.date);
      ingest(obj.data);
    }
    entries.forEach((record, id) => history.set(id, record));
  }

  // Rebase from the newest close backwards. Never change a prior array in place.
  function append(old, rows, from, to) {
    if (!Array.isArray(rows)) return null;
    if (!rows.length) return {until:to, a:old};
    let last = from;
    for (const row of rows) {
      if (!Array.isArray(row) || row.length !== 7) return null;
      const d = day(row[0]);
      if (!(d > last && d <= to) || !valid(row[1], row[2], row[3], row[4], row[5])
          || !positive(row[6])) return null;
      last = d;
    }
    const length = Math.min(LIMIT, rows.length + old.length / WIDTH);
    const a = new Float64Array(length * WIDTH);
    let pos = a.length, factor = 1;
    for (let i = rows.length - 1; i >= 0 && pos; --i) {
      const row = rows[i];
      pos -= WIDTH;
      a[pos] = day(row[0]);
      for (let j = 1; j <= 4; j++) a[pos+j] = row[j] * factor;
      a[pos+5] = row[5];
      const prior = i ? rows[i-1][2] : old[old.length-WIDTH+2];
      if (pos) factor *= row[6] / prior;
      if (!positive(factor)) return null;
    }
    const start = old.length - pos;
    for (let i = 0; i < pos; i += WIDTH) {
      a[i] = old[start+i];
      for (let j = 1; j <= 4; j++) a[i+j] = old[start+i+j] * factor;
      a[i+5] = old[start+i+5];
    }
    return {until:to, a};
  }

  async function prepareOnce(ids, target, report) {
    ready = null;
    const stamp = day(target);
    if (!Number.isInteger(stamp) || !Array.isArray(ids) || !ids.length ||
        ids.some(id => typeof id !== 'string' || !ticker.test(id))) throw new Error('无效行情日期或股票代码');
    const wanted = new Set(ids);
    const cold = Array.from(wanted).filter(id => !history.has(id));
    if (cold.length) {
      report('读取本机日线…');
      for (let i = 0; i < cold.length; i += 240) await storage(cold.slice(i, i+240), false);
      if (!packageTried && cold.some(id => !history.has(id))) {
        packageTried = true;
        try { await loadPackage(); } catch (_) { report('未读取到内置行情，正在联网补齐…'); }
      }
    }
    let to = stamp - 1;
    while (!trading(to)) {
      if (stamp - to > 20) throw new Error('交易日历不可用，请稍后重试');
      --to;
    }
    const groups = new Map();
    let complete = 0;
    for (const id of wanted) {
      const record = history.get(id);
      if (record && record.until >= to && record.until <= stamp) {
        complete++;
        continue;
      }
      const start = record && record.until < to ? Math.max(to-365, record.until) : to-365;
      if (!groups.has(start)) groups.set(start, []);
      groups.get(start).push(id);
    }
    for (const [from, group] of groups) {
      const batch = Math.min(60, Math.floor(3600 / (to-from+5)));
      for (let i = 0; i < group.length; i += batch) {
        report('补齐日线 ' + complete + ' / ' + wanted.size);
        const part = group.slice(i, i+batch);
        const url = '/daily?ids=' + part.join(',') + '&from=' + iso(from) + '&to=' + iso(to);
        let response;
        try {
          const raw = await root.fetch(url);
          if (raw.ok !== false) response = await raw.json();
        } catch (_) { /* incomplete results are rejected below */ }
        const data = response && response.data;
        const good = new Map(), days = new Set();
        let first = to+1;
        if (data && typeof data === 'object') {
          for (const id of part) {
            const prior = history.get(id);
            const old = prior && prior.until === from ? prior.a : new Float64Array(0);
            const record = append(old, data[id], from, to);
            if (!record) continue;
            good.set(id, record);
            if (old.length) first = from+1;
            else if (data[id].length) first = Math.min(first, day(data[id][0][0]));
            for (const bar of data[id]) days.add(day(bar[0]));
          }
        }
        // A market-wide gap is not a mass suspension. Avoid caching an
        // incomplete trading day while the source is still being updated.
        // A batch of IPOs may not have traded at the start of a cold rebuild.
        if (response && response.received != null && (!Number.isInteger(response.received)
            || response.received < good.size || response.received > part.length))
          throw new Error('日线返回数量不一致，请稍后重试');
        if (good.size >= 8) {
          for (let d = first; d <= to; d++) {
            if (trading(d) && !days.has(d)) throw new Error('行情源尚缺 ' + iso(d) + ' 的交易数据，请稍后重试');
          }
        }
        good.forEach((record, id) => history.set(id, record));
        await storage(Array.from(good.keys()), true);
        complete += good.size;
        if (good.size !== part.length)
          throw new Error('日线未补齐，已完成 ' + complete + ' / ' + wanted.size + '，请稍后重试');
      }
    }
    ready = {stamp, wanted, target};
  }

  function prepare(ids, targetDate, onProgress) {
    const report = typeof onProgress === 'function' ? onProgress : () => {};
    const task = pending.then(() => prepareOnce(ids, targetDate, report));
    pending = task.catch(() => {});
    return task;
  }
  function materialize(a, stamp, today, ref) {
    let end = a.length;
    while (end && a[end-WIDTH] >= stamp) end -= WIDTH;
    const factor = end ? ref / a[end-WIDTH+2] : 1;
    const rows = [];
    for (let i = Math.max(0, end-(LIMIT-1)*WIDTH); i < end; i+=WIDTH) {
      rows.push([iso(a[i]), a[i+1]*factor, a[i+2]*factor, a[i+3]*factor, a[i+4]*factor, a[i+5]]);
    }
    rows.push(today.slice());
    return rows;
  }
  function current(quotes) {
    if (!ready) throw new Error('日线尚未准备完成');
    const {stamp, wanted, target} = ready;
    const token = target.replace(/-/g, '');
    const snapshot = new Map();
    for (const q of Array.isArray(quotes) ? quotes : []) {
      if (!q || !wanted.has(q.id) || typeof q.time !== 'string' || q.time.slice(0, 8) !== token
          || !/^\d{14}$/.test(q.time) || !valid(q.open, q.price, q.high, q.low, q.volume)
          || !positive(q.prev)) continue;
      if (!snapshot.has(q.id) || snapshot.get(q.id).time < q.time) snapshot.set(q.id, q);
    }
    const result = {};
    for (const [id, q] of snapshot) {
      const a = history.get(id).a, ref = q.prev;
      const today = [target, q.open, q.price, q.high, q.low, q.volume];
      Object.defineProperty(result, id, {enumerable:true, get:() => materialize(a, stamp, today, ref)});
    }
    return result;
  }
  root.Series = Object.freeze({prepare, current});
})(typeof globalThis === 'undefined' ? window : globalThis);
