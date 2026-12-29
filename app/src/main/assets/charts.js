// Mobile daily charts. Input rows are [date, open, close, high, low, volume].
(function (root) {
  'use strict';
  const ink = '#171722', muted = '#6f6c83', accent = '#5942b7';
  const red = '#e34540', green = '#00956b', neutral = '#758786';
  const ma = [[5, '#b66a09'], [10, '#326fc1'], [20, '#8858b2']];
  const instances = new WeakMap();
  let serial = 0;
  const number = n => typeof n === 'number' && Number.isFinite(n);
  const positive = n => number(n) && n > 0;
  const fmt = (n, places) => number(n) ? n.toFixed(places) : '—';
  const compact = n => !number(n) ? '—' : n >= 1e8
    ? fmt(n / 1e8, 2) + '亿' : n >= 1e4 ? fmt(n / 1e4, 2) + '万' : fmt(n, 0);
  const tone = (a, b) => a > b ? red : a < b ? green : neutral;
  const xy = (x, y) => x.toFixed(2) + ',' + y.toFixed(2);
  function line(points, color, size) {
    return '<path d="M' + points.join(' L') + '" fill="none" stroke="' + color
      + '" stroke-linejoin="round" stroke-linecap="round" stroke-width="' + size + '"/>';
  }
  function shaded(points, base, color, opacity) {
    const id = 'idcFill' + ++serial;
    return '<defs><linearGradient id="' + id + '" x1="0" y1="0" x2="0" y2="1">'
      + '<stop stop-color="' + color + '" stop-opacity="' + opacity + '"/>'
      + '<stop offset="1" stop-color="' + color + '" stop-opacity="0.01"/></linearGradient></defs>'
      + '<path fill="url(#' + id + ')" d="M' + points.join(' L') + ' L'
      + points[points.length - 1].split(',')[0] + ',' + base + ' L'
      + points[0].split(',')[0] + ',' + base + ' Z"/>';
  }
  function spark(bars, width = 88, height = 32) {
    if (!Array.isArray(bars)) return '';
    const v = bars.filter(Array.isArray).map(row => row[2]).filter(positive);
    if (v.length < 2) return '';
    const w = positive(width) ? Math.max(width, 8) : 88;
    const h = positive(height) ? Math.max(height, 8) : 32;
    const min = Math.min(...v), max = Math.max(...v);
    const color = tone(v[v.length - 1], v[0]);
    const points = v.map((p, i) => xy(1 + (w - 4) * i / (v.length - 1),
      max === min ? h / 2 : 3 + (max - p) / (max - min) * (h - 6)));
    const end = points[points.length - 1].split(',');
    return '<svg xmlns="http://www.w3.org/2000/svg" width="' + w + '" height="' + h
      + '" viewBox="0 0 ' + w + ' ' + h + '" aria-hidden="true">'
      + shaded(points, h, color, 0.19) + line(points, color, 1.7)
      + '<circle cx="' + end[0] + '" cy="' + end[1] + '" r="2.25" fill="' + color + '"/></svg>';
  }

  // Initialise the EMA recurrences at the first observable close. Calculate on
  // the entire history before windowing to avoid changing values on zoom.
  function prepare(rows) {
    const out = [];
    const sums = [0, 0, 0];
    let fast, slow, dea = 0;
    for (const row of (Array.isArray(rows) ? rows : [])) {
      if (!Array.isArray(row)) continue;
      const [date, o, c, h, l, volume] = row;
      if (typeof date !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(date) || !positive(c)) continue;
      const i = out.length;
      const candle = positive(o) && positive(h) && positive(l)
        && h >= Math.max(o, c) && l <= Math.min(o, c);
      const prev = i ? out[i - 1].c : null;
      const avg = ma.map(([n], k) => {
        sums[k] += c - (i >= n ? out[i - n].c : 0);
        return i + 1 >= n ? sums[k] / n : null;
      });
      fast = i ? fast + (c - fast) * 2 / 13 : c;
      slow = i ? slow + (c - slow) * 2 / 27 : c;
      const dif = fast - slow;
      dea += (dif - dea) * 2 / 10;
      const macd = 2 * (dif - dea);
      out.push({date, o, c, h, l, v: number(volume) && volume >= 0 ? volume : null,
        candle, avg, dif, dea, macd, color: tone(c, candle ? o : prev || c),
        pct: prev ? (c / prev - 1) * 100 : null});
    }
    return out;
  }
  const css = `
.idc { width:100%; background:white; color:#171722; font-size:12px; font-weight:500;
  line-height:1.45; font-variant-numeric:tabular-nums; user-select:none; -webkit-user-select:none; }
.idc .idc-row { display:flex; justify-content:space-between; align-items:center; gap:6px; flex-wrap:wrap }
.idc .idc-tabs { display:inline-flex; align-items:center; border-radius:10px; background:#f3f6f5; padding:2px }
.idc button.idc-btn { box-sizing:border-box; appearance:none; background:transparent; border:0;
  color:#607471; font:inherit; font-weight:500; padding:0 9px; min-width:0; min-height:0;
  width:auto; height:30px; border-radius:8px; line-height:30px; margin:0; cursor:pointer; box-shadow:none }
.idc button.idc-btn[aria-pressed="true"] { background:#fff; color:#5942b7; font-weight:700;
  box-shadow:0 1px 4px rgba(16,68,58,.12) }
.idc button.idc-btn:disabled { opacity:.48; cursor:default }
.idc .idc-help { color:#6f6c83; font-size:11px }
.idc .idc-btn.idc-reset { color:#5942b7; padding:0; height:26px; line-height:26px }
.idc .idc-day { margin-top:9px; min-height:26px }
.idc .idc-ohlc { font-size:12px; color:#6f6c83; margin:1px 0 7px }
.idc .idc-ohlc.idc-two { display:grid; grid-template-columns:repeat(2,max-content); row-gap:2px }
.idc .idc-ohlc b { color:#171722; font-weight:600; margin-left:2px }
.idc .idc-avg,.idc .idc-values { font-size:11px; letter-spacing:-.05px }
.idc .idc-values { min-height:17px; margin-top:6px; color:#6f6c83 }
.idc .idc-graph { display:block; width:100%; max-width:none; overflow:visible; touch-action:pan-y; cursor:crosshair }
.idc .idc-indicator { margin:5px 0 0 }
.idc .idc-empty { color:#6f6c83; text-align:center; padding:32px 0; font-size:13px }
`;
  function tabs(key, choices, active) {
    return '<div class="idc-tabs">' + choices.map(([id, label]) =>
      '<button type="button" class="idc-btn" data-' + key + '="' + id
        + '" aria-pressed="' + (active === id) + '">' + label + '</button>').join('') + '</div>';
  }
  function label(x, y, text, align = 'start') {
    return '<text x="' + x + '" y="' + y + '" fill="' + muted + '" font-size="11" text-anchor="'
      + align + '">' + text + '</text>';
  }
  function rule(x, y, w) {
    return '<path d="M' + xy(x, y) + ' H' + w + '" stroke="#eae9f4" stroke-width="1"/>';
  }
  function rectangle(x, y1, y2, w, color, hollow) {
    const h = Math.max(1, Math.abs(y2 - y1));
    return '<rect x="' + (x - w / 2).toFixed(2) + '" y="' + Math.min(y1, y2).toFixed(2)
      + '" width="' + w.toFixed(2) + '" height="' + h.toFixed(2)
      + '" fill="' + (hollow ? 'white" stroke="' + color : color) + '"/>';
  }
  function overlay() {
    return '<g class="idc-cursor" pointer-events="none"></g>';
  }
  function mount(el, bars) {
    if (instances.has(el)) instances.get(el)();
    const data = prepare(bars);
    const end = data.length - 1;
    if (end < 0) {
      el.innerHTML = '<div class="idc"><style>' + css + '</style>'
        + '<div class="idc-empty">暂无可用日线数据</div></div>';
      return () => {};
    }
    const digits = data.some(d => Math.abs(Math.round(d.c * 100) - d.c * 100) > 1e-6) ? 3 : 2;
    const validK = data.some(d => d.candle);
    let period = data.length > 20 ? 60 : 20, chart = validK ? 'k' : 'line', indicator = 'vol';
    const shell = '<svg xmlns="http://www.w3.org/2000/svg" class="idc-graph" role="img"';
    el.innerHTML = '<div class="idc"><style>' + css + '</style><div class="idc-row">'
      + tabs('chart', [['k', '日K'], ['line', '收盘线']], chart)
      + tabs('period', [[20, '20日'], [60, '60日'], [120, '120日']], period)
      + '</div><div class="idc-row idc-day"></div><div class="idc-row idc-ohlc"></div>'
      + '<div class="idc-row idc-avg"></div>' + shell + ' aria-label="日线价格和均线"></svg>'
      + '<div class="idc-row idc-indicator">' + tabs('indicator', [['vol', '成交量'], ['macd', 'MACD']], indicator)
      + '<span class="idc-vol"></span></div><div class="idc-row idc-values"></div>'
      + shell + ' aria-label="成交量"></svg></div>';
    const host = el.querySelector('.idc');
    const find = selector => host.querySelector(selector);
    if (!validK) find('[data-chart="k"]').disabled = true;
    const [main, sub] = host.querySelectorAll('svg');
    const day = find('.idc-day'), prices = find('.idc-ohlc'), avg = find('.idc-avg');
    const volume = find('.idc-vol'), values = find('.idc-values');
    const mainH = 194, lowerH = 98, top = 13, bottom = mainH - 10, base = lowerH - 22;
    let width, left, right, selected = end, start, step, px, py;
    function select(index) {
      selected = Math.max(start, Math.min(end, index));
      const d = data[selected];
      const pct = number(d.pct) ? ' <span style="color:' + tone(d.pct, 0) + '">'
        + (d.pct > 0 ? '+' : '') + fmt(d.pct, 2) + '%</span>' : '';
      const inspecting = selected !== end;
      day.innerHTML = '<span>' + d.date + pct + '</span>' + (inspecting
        ? '<button type="button" class="idc-btn idc-reset" data-reset>回到最新</button>'
        : '<span class="idc-help">左右滑动查看</span>');
      prices.innerHTML = [['开', d.o], ['收', d.c], ['高', d.h], ['低', d.l]].map(([k, n]) =>
        '<span>' + k + '<b>' + (positive(n) ? fmt(n, digits) : '—') + '</b></span>').join('');
      avg.innerHTML = ma.map(([n, color], k) => '<span style="color:' + color + '">MA'
        + n + ' ' + fmt(d.avg[k], digits) + '</span>').join('');
      volume.textContent = indicator === 'vol' ? compact(d.v) : '';
      values.hidden = indicator === 'vol';
      values.style.display = indicator === 'vol' ? 'none' : 'flex';
      values.innerHTML = indicator === 'vol' ? '' : '<span style="color:' + ma[0][1] + '">DIF '
        + fmt(d.dif, 3) + '</span><span style="color:' + ma[1][1] + '">DEA '
        + fmt(d.dea, 3) + '</span><span style="color:' + tone(d.macd, 0) + '">柱 '
        + fmt(d.macd, 3) + '</span>';
      const x = px(selected - start), y = py(d.c);
      const cross = ' fill="none" stroke="#496360" stroke-dasharray="3 3"/>';
      main.querySelector('.idc-cursor').innerHTML = inspecting
        ? '<path d="M' + xy(x, top) + ' V' + bottom + ' M' + xy(left, y) + ' H' + right + '"' + cross
          + '<circle cx="' + x + '" cy="' + y + '" r="3.3" fill="' + accent + '" stroke="white" stroke-width="1.5"/>' : '';
      sub.querySelector('.idc-cursor').innerHTML = inspecting
        ? '<path d="M' + xy(x, 5) + ' V' + base + '"' + cross : '';
    }
    function draw() {
      width = Math.max(160, Math.round(host.clientWidth || 300));
      main.setAttribute('viewBox', '0 0 ' + width + ' ' + mainH);
      sub.setAttribute('viewBox', '0 0 ' + width + ' ' + lowerH);
      sub.setAttribute('aria-label', indicator === 'vol' ? '成交量' : 'MACD');
      start = Math.max(0, data.length - period);
      const rows = data.slice(start);
      const bounds = [];
      rows.forEach(d => {
        bounds.push(d.c);
        if (chart === 'k' && d.candle) bounds.push(d.l, d.h);
        d.avg.forEach(n => { if (number(n)) bounds.push(n); });
      });
      const max = Math.max(...bounds), min = Math.min(...bounds);
      const pad = Math.max((max - min) * 0.075, Math.pow(10, -digits) * 2);
      const lo = Math.max(0, min - pad), hi = max + pad;
      const glyphs = fmt(hi, digits).length;
      prices.classList.toggle('idc-two', width < 4 * (glyphs * 7 + 14) + 18);
      const volumePeak = Math.max(...rows.map(d => d.v || 0));
      left = Math.max(39, glyphs * 6.9 + 7, compact(volumePeak).length * 6.9 + 9);
      right = width - 3;
      step = (right - left) / rows.length;
      px = i => left + step * (i + 0.5);
      py = price => top + (hi - price) / (hi - lo) * (bottom - top);
      const barWidth = Math.min(10, Math.max(1, step * 0.68));
      let graph = '';
      for (let i = 0; i <= 4; i++) {
        const y = top + (bottom - top) * i / 4;
        graph += rule(left, y, right) + label(0, y + 3.5, fmt(hi - (hi - lo) * i / 4, digits));
      }
      if (chart === 'k') {
        rows.forEach((d, i) => {
          const x = px(i), y = py(d.c);
          if (d.candle) {
            graph += line([xy(x, py(d.h)), xy(x, py(d.l))], d.color, 1)
              + rectangle(x, py(d.o), y, barWidth, d.color, d.c > d.o && barWidth > 3);
          } else {
            graph += line([xy(x - barWidth / 2, y), xy(x + barWidth / 2, y)], neutral, 1.3);
          }
        });
      } else {
        const points = rows.map((d, i) => xy(px(i), py(d.c)));
        graph += shaded(points, bottom, accent, 0.13) + line(points, accent, 1.8)
          + '<circle cx="' + px(rows.length - 1) + '" cy="' + py(data[end].c) + '" r="2.5" fill="' + accent + '"/>';
      }
      ma.forEach(([, color], k) => {
        const points = [];
        rows.forEach((d, i) => { if (number(d.avg[k])) points.push(xy(px(i), py(d.avg[k]))); });
        if (points.length > 1) graph += line(points, color, 1.25);
      });
      let lower = rule(left, base, right);
      if (indicator === 'vol') {
        const peak = volumePeak;
        if (peak > 0) {
          lower += label(0, 14, compact(peak)) + rule(left, 8, right);
          rows.forEach((d, i) => {
            if (d.v > 0) lower += rectangle(px(i), base - (base - 8) * d.v / peak, base, barWidth, d.color, false);
          });
        } else if (!rows.some(d => number(d.v))) {
          lower += label(width / 2, base / 2, '暂无成交量', 'middle');
        }
      } else {
        const peak = Math.max(1e-8, ...rows.map(d => Math.max(Math.abs(d.dif), Math.abs(d.dea), Math.abs(d.macd))));
        const mid = (base + 6) / 2;
        const y = n => mid - (mid - 6) * n / peak;
        lower += rule(left, mid, right) + label(0, mid + 4, '0');
        rows.forEach((d, i) => {
          if (d.macd) lower += rectangle(px(i), mid, y(d.macd), barWidth, tone(d.macd, 0), false);
        });
        lower += line(rows.map((d, i) => xy(px(i), y(d.dif))), ma[0][1], 1.35)
          + line(rows.map((d, i) => xy(px(i), y(d.dea))), ma[1][1], 1.35);
      }
      const dateY = lowerH - 5;
      if (rows.length === 1) lower += label(px(0), dateY, rows[0].date, 'middle');
      else {
        lower += label(left, dateY, rows[0].date.slice(5)) + label(right, dateY, data[end].date.slice(5), 'end');
        if (rows.length >= 5 && width >= 220) {
          const middle = Math.floor(rows.length / 2);
          lower += label(px(middle), dateY, rows[middle].date.slice(5), 'middle');
        }
      }
      main.innerHTML = graph + overlay();
      sub.innerHTML = lower + overlay();
      select(selected);
    }
    host.addEventListener('click', e => {
      const button = e.target.closest('button');
      if (!button || button.disabled) return;
      if (button.hasAttribute('data-reset')) { select(end); return; }
      if (button.dataset.period) period = Number(button.dataset.period);
      if (button.dataset.chart) chart = button.dataset.chart;
      if (button.dataset.indicator) indicator = button.dataset.indicator;
      for (const peer of button.parentElement.children) peer.setAttribute('aria-pressed', String(peer === button));
      draw();
    });
    for (const svg of [main, sub]) {
      const inspect = e => {
        const box = svg.getBoundingClientRect();
        if (box.width <= 0) return;
        const x = (e.clientX - box.left) * width / box.width;
        const index = Math.max(start, Math.min(end, start + Math.floor((x - left) / step)));
        if (index !== selected) select(index);
      };
      svg.addEventListener('pointerdown', e => {
        if (e.isPrimary === false) return;
        if (svg.setPointerCapture) svg.setPointerCapture(e.pointerId);
        inspect(e);
      });
      svg.addEventListener('pointermove', e => {
        if (e.isPrimary !== false && (e.buttons || svg.hasPointerCapture(e.pointerId))) inspect(e);
      });
    }
    draw();
    const observer = typeof ResizeObserver === 'function' && new ResizeObserver(() => {
      if (host.clientWidth && host.clientWidth !== width) draw();
    });
    if (observer) observer.observe(host);
    const dispose = () => {
      if (observer) observer.disconnect();
      if (host.parentNode === el) el.removeChild(host);
      if (instances.get(el) === dispose) instances.delete(el);
    };
    instances.set(el, dispose);
    return dispose;
  }
  root.Charts = {mount, spark};
})(typeof globalThis === 'undefined' ? window : globalThis);
