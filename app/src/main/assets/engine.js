(function (root) {
  'use strict';
  // Includes Shanghai Main Board and STAR, Shenzhen Main Board and ChiNext.
  function isStock(id) {
    return typeof id === 'string' && /^(?:sh(?:60|68)|sz(?:00|30))\d{4}$/.test(id);
  }

  // SSE holidays. Later years use weekdays, with a separate feed freshness check.
  // https://www.sse.com.cn/disclosure/dealinstruc/closed/c/c_20251222_10802510.shtml
  // https://www.sse.com.cn/disclosure/dealinstruc/closed/c/c_20261224_10842072.shtml
  const holidays = [
    [20260101,20260103], [20260215,20260223], [20260404,20260406],
    [20260501,20260505], [20260619,20260621], [20260925,20260927], [20261001,20261007],
    [20270101,20270103], [20270205,20270213], [20270403,20270405],
    [20270501,20270505], [20270609,20270609], [20270915,20270915], [20271001,20271007]
  ];
  const dayMs = 86400000, offset = 8 * 3600000, maxDelay = 120000;
  // Calculate in an explicitly shifted UTC timeline so the phone's local zone
  // (and e.g. DST while travelling) does not change the exchange session.
  function tradingDate(day) {
    const d = new Date(day);
    const date = d.getUTCFullYear() * 10000 + (d.getUTCMonth() + 1) * 100 + d.getUTCDate();
    return d.getUTCDay() % 6 !== 0 && !holidays.some(pair => date >= pair[0] && date <= pair[1]);
  }
  function session(at) {
    const day = Math.floor(at / dayMs) * dayMs;
    const minute = (at - day) / 60000;
    if (!tradingDate(day) || minute < 570) return 'previous';
    if (minute < 690 || (minute >= 780 && minute < 900)) return 'live';
    return minute < 780 ? 'break' : 'closed';
  }
  function isTrading(nowMs = Date.now()) {
    return Number.isFinite(nowMs) && session(nowMs + offset) === 'live';
  }
  function parseTime(t) {
    if (typeof t !== 'string' || !/^20\d{12}$/.test(t)) return NaN;
    const year = +t.slice(0,4), month = +t.slice(4,6), date = +t.slice(6,8);
    const hour = +t.slice(8,10), minute = +t.slice(10,12), second = +t.slice(12);
    const at = Date.UTC(year, month-1, date, hour, minute, second);
    const d = new Date(at);
    if (hour > 23 || minute > 59 || second > 59 || d.getUTCMonth() + 1 !== month ||
        d.getUTCDate() !== date || !tradingDate(at) || hour*60 + minute < 570) return NaN;
    return at;
  }
  function positive(x) { return Number.isFinite(x) && x > 0; }
  function snapshot(quotes, nowMs) {
    const at = nowMs + offset;
    const current = session(at);
    const today = Math.floor(at / dayMs) * dayMs;
    let target = today, floor, ceiling;
    if (current === 'live') {
      const start = today + (at - today >= 780 * 60000 ? 780 : 570) * 60000;
      floor = Math.max(start, at - maxDelay);
      ceiling = at + 15000;
    } else if (current === 'break') {
      // Different feeds timestamp the final print on either side of 11:30.
      floor = today + 689 * 60000;
      ceiling = Math.min(at + 15000, today + 780 * 60000 - 1);
    } else {
      if (current === 'previous') {
        do { target -= dayMs; } while (!tradingDate(target));
      }
      // Closing batch stamps can range from 14:59:xx to after 15:00.
      floor = target + 899 * 60000;
      ceiling = Math.min(at + 15000, target + dayMs - 1);
    }
    // Thousands of rows in a market scan typically share a handful of stamps.
    const seen = new Map(), stamps = new Map();
    let time = '', fallback = '';
    for (const q of Array.isArray(quotes) ? quotes : []) {
      if (!q || !isStock(q.id) || !positive(q.price) || !positive(q.amount)) continue;
      if (!stamps.has(q.time)) stamps.set(q.time, parseTime(q.time));
      const stamp = stamps.get(q.time);
      if (!Number.isFinite(stamp)) continue;
      if (q.time > fallback) fallback = q.time;
      if (stamp < floor || stamp > ceiling || !Number.isFinite(at)) continue;
      if (seen.has(q.id) && seen.get(q.id).time >= q.time) continue;
      if (q.time > time) time = q.time;
      seen.set(q.id,q);
    }
    const rows = Array.from(seen.values());
    if (!time) return {state:fallback ? 'stale' : 'empty', time:fallback, rows};
    return {state:current === 'previous' ? 'closed' : current, time, rows};
  }
  const labels = {live:'交易中', break:'午间休市', closed:'收盘回顾', stale:'行情待更新', empty:'暂无行情'};
  function status(quotes, nowMs = Date.now()) {
    const s = snapshot(quotes, nowMs);
    return {state:s.state, label:labels[s.state], time:s.time, count:s.rows.length};
  }
  const descriptions = {
    balanced: '均衡看日内波动（40 分）、成交额（35 分）和涨跌幅（25 分）。振幅不超 5%，涨跌幅在 −1% 至 4% 之间。振幅越小、涨跌幅越接近 +1.5%，得分越高。',
    trend: '趋势只看今天。要求高于昨收和今开，现价处在日内高低价区间的上方 40%。涨幅占 40 分（涨 3% 满分），接近日内高点占 35 分，成交额占 25 分。',
    value: '估值要求市盈率在 0 到 25 倍之间、市净率在 0 到 3 倍之间，均需大于零。两项越低分越高，各占 45 分和 35 分。成交额占 20 分。缺估值数据时不入选。'
  };
  function rules(mode) {
    return (descriptions[mode] || descriptions.balanced) +
      ' 从沪深 A 股中剔除 ST、退市标记、上市初期标记、除权除息标记、价量异常、涨跌幅绝对值达 7% 或振幅达 9% 的股票。成交额至少 2000 万元，按对数计分，15 亿元满分。匹配分从高到低取前 10 名，同分时成交额高的在前。分数表示规则匹配度，不代表上涨概率。';
  }
  const times = x => +x.toFixed(2) + ' 倍';
  const fmtPct = x => x.toFixed(2) + '%';
  const percent = x => (x > 0 ? '+' : '') + x.toFixed(2) + '%';
  function amountText(x) {
    return '成交 ' + (x >= 1e8 ? (x / 1e8).toFixed(1) + ' 亿' : Math.round(x / 1e4) + ' 万');
  }
  function evaluate(q, mode) {
    if (typeof q.name !== 'string' || !q.name.trim() ||
        /ST|退|停牌|^(N|C|XD|XR|DR)/i.test(q.name.replace(/\s/g,'')) ||
        ![q.prev,q.low,q.high,q.open].every(positive) || q.amount < 2e7 ||
        q.high <= q.low || q.high < Math.max(q.price,q.open) || q.low > Math.min(q.price,q.open) ||
        !Number.isFinite(q.pct) || Math.abs(q.pct) >= 7 ||
        Math.abs(100 * (q.price / q.prev - 1) - q.pct) > 0.1) return null;
    const range = 100 * (q.high - q.low) / q.prev;
    if (range >= 9) return null;
    const position = (q.price - q.low) / (q.high - q.low);
    const liquidity = Math.min(1, Math.log(q.amount / 2e7) / Math.log(75));
    const volume = amountText(q.amount);
    let score, reasons, risk;
    if (mode === 'value') {
      if (!positive(q.pe) || q.pe > 25 || !positive(q.pb) || q.pb > 3) return null;
      score = 45 * (1 - q.pe / 25) + 35 * (1 - q.pb / 3) + 20 * liquidity;
      reasons = ['市盈率 ' + times(q.pe), '市净率 ' + times(q.pb), volume];
      risk = q.pb < 1 ? '股价比每股净资产低 '+Math.round((1-q.pb)*100)+'%，留意资产质量。' : '行业估值差异大，需核实利润能否持续。';
    } else if (mode === 'trend') {
      if (q.pct <= 0 || q.price <= Math.max(q.open,q.prev) || position < 0.6) return null;
      score = 40 * Math.min(q.pct / 3, 1) + 35 * position + 25 * liquidity;
      reasons = ['较今开 ' + percent(100 * (q.price / q.open - 1)),
        '距最高价 ' + (100 * (q.high - q.price) / q.high).toFixed(2) + '%', volume];
      risk = '当日已涨 '+fmtPct(q.pct)+'，短时强势可能反转。';
    } else {
      if (q.pct < -1 || q.pct > 4 || range > 5) return null;
      score = 40 * (1 - range / 5) + 35 * liquidity + 25 * (1 - Math.abs(q.pct - 1.5) / 2.5);
      reasons = ['日内振幅 ' + range.toFixed(2) + '%', volume, '较昨收 ' + percent(q.pct)];
      if (q.pe < 0) risk = '公司近四个季度合计亏损，留意经营风险。';
      else if (q.pe >= 60) risk = '市盈率约 '+Math.round(q.pe)+' 倍，留意高估值风险。';
      else if (q.price < q.open) risk = '低于今开 '+fmtPct(100*(1-q.price/q.open))+'，仍有下探风险。';
      else if (range >= 3) risk = '日内振幅已达 3%，波动可能加剧。';
      else if (q.pct < 0) risk = '尚未回到昨收价，反弹可能难以延续。';
      else if (position > 0.9) risk = '接近日内高点，留意冲高回落。';
      else risk = '从日内高点回落 '+fmtPct(100*(1-q.price/q.high))+'，留意回调。';
    }
    return {id:q.id, score:Math.round(score * 10) / 10, reasons, risk};
  }
  // The caller also checks feed coverage before displaying the top ten.
  function rank(quotes, mode = 'balanced', nowMs = Date.now()) {
    const rows = snapshot(quotes, nowMs).rows;
    const items = [];
    for (const q of rows) {
      const result = evaluate(q, mode);
      if (result) items.push({result, amount:q.amount});
    }
    items.sort((a,b) => b.result.score - a.result.score || b.amount - a.amount ||
      a.result.id.localeCompare(b.result.id));
    return items.slice(0,10).map(item => item.result);
  }
  root.Engine = Object.freeze({rank, rules, status, isTrading, isStock,
    eligible:(quotes,now=Date.now())=>snapshot(quotes,now).rows});
})(typeof globalThis !== 'undefined' ? globalThis : window);
