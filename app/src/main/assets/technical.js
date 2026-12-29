/* Android daily-bar rules. These are explicit local definitions, not vendor
   formulas. Each requested indicator is evaluated at most once per stock. */
(function (root) {
  'use strict';
  const rules = Object.create(null);
  const add = (key, min, text, test) => { rules[key] = {min, text, test}; };
  const positive = x => Number.isFinite(x) && x > 0;
  const eps = 1e-9;
  const upCross = (old, now) => old <= eps && now > eps;
  const downCross = (old, now) => old >= -eps && now < -eps;
  const average = (rows, last, period, col) => {
    let sum = 0;
    for (let i = last - period + 1; i <= last; i++) {
      const v = rows[i][col];
      if (!Number.isFinite(v) || v < 0) return NaN;
      sum += v;
    }
    return sum / period;
  };
  function extreme(rows, end, length, col, high) {
    let result = rows[end][col];
    for (let i = end - 1; i > end - length; --i) {
      const v = rows[i][col];
      if (high ? v > result : v < result) result = v;
    }
    return result;
  }

  // EMA recurrence and first close seed align with charts.js. Keep only
  // the last three histogram values and the two DIF values for divergence.
  function macd(x) {
    if (x.macd) return x.macd;
    let a = x.closes ? x.closes[0] : x.r[0][2], b = a, signal = 0, dif = 0;
    let h = 0, prev = 0, before = 0, priorDif;
    for (let i = 1; i <= x.i; ++i) {
      const c = x.closes ? x.closes[i] : x.r[i][2];
      a += (c-a)*2/13;
      b += (c-b)*2/27;
      dif = a-b;
      signal += (dif-signal)*2/10;
      before = prev;
      prev = h;
      h = 2*(dif-signal);
      if (i === x.trough) priorDif = dif;
    }
    return x.macd = {h,prev,before,dif,priorDif};
  }
  function kdj(x) {
    if (x.kdj) return x.kdj;
    let k = 50, d = 50, oldK, oldD, priorK;
    for (let i = 8; i <= x.i; ++i) {
      const max = extreme(x.r,i,9,3,true), min = extreme(x.r,i,9,4,false);
      const rsv = max === min ? 50 : 100*(x.r[i][2]-min)/(max-min);
      oldK = k;
      oldD = d;
      k = (2*k+rsv)/3;
      d = (2*d+k)/3;
      if (i === x.trough) priorK = k;
    }
    return x.kdj = {k,d,priorK,golden:upCross(oldK-oldD,k-d)};
  }
  function rsi(x, n) {
    if (x.rsi[n]) return x.rsi[n];
    let gains = 0, absolute = 0, value, old, prior;
    for (let i = 1; i <= x.i; ++i) {
      const change = x.r[i][2]-x.r[i-1][2];
      if (i <= n) {
        gains += Math.max(change,0);
        absolute += Math.abs(change);
        if (i < n) continue;
        gains /= n;
        absolute /= n;
      } else {
        gains += (Math.max(change,0)-gains)/n;
        absolute += (Math.abs(change)-absolute)/n;
      }
      old = value;
      value = absolute > eps ? gains/absolute*100 : 50;
      if (i === x.trough) prior = value;
    }
    return x.rsi[n] = {old,value,prior};
  }
  function sarUp(x) {
    const r = x.r;
    let bull = r[1][2] >= r[0][2];
    let point = bull ? Math.min(r[0][4],r[1][4]) : Math.max(r[0][3],r[1][3]);
    let peak = bull ? Math.max(r[0][3],r[1][3]) : Math.min(r[0][4],r[1][4]);
    let acceleration = 0.02, wasBull;
    for (let i = 2; i <= x.i; ++i) {
      wasBull = bull;
      point += acceleration*(peak-point);
      point = bull ? Math.min(point,r[i-1][4],r[i-2][4]) : Math.max(point,r[i-1][3],r[i-2][3]);
      if (bull ? r[i][4] < point : r[i][3] > point) {
        point = peak;
        bull = !bull;
        peak = bull ? r[i][3] : r[i][4];
        acceleration = 0.02;
      } else if (bull ? r[i][3] > peak : r[i][4] < peak) {
        peak = bull ? r[i][3] : r[i][4];
        acceleration = Math.min(0.2,acceleration+0.02);
      }
    }
    return !wasBull && bull;
  }
  function ma(x,n,ago=0) {
    const key = n*2 + ago;
    if (x.ma[key] === undefined) x.ma[key] = average(x.r,x.i-ago,n,2);
    return x.ma[key];
  }
  const bias = (x,n,i) => 100*(x.r[i][2]/average(x.r,i,n,2)-1);
  function boll(x,ago) {
    if (x.boll[ago]) return x.boll[ago];
    const mid = ma(x,20,ago), end = x.i-ago;
    let sum = 0;
    for (let i = end-19; i <= end; i++) sum += (x.r[i][2]-mid)**2;
    const width = 2*Math.sqrt(sum/20);
    return x.boll[ago] = {upper:mid+width,mid,lower:mid-width};
  }
  function bollBreak(x,line,rising) {
    const cross = rising ? upCross : downCross;
    return cross(x.y[2]-boll(x,1)[line],x.c-boll(x,0)[line]);
  }
  function maLong(x) {
    const a = ma(x,5), b = ma(x,10), c = ma(x,20);
    const aa = ma(x,5,1), bb = ma(x,10,1), cc = ma(x,20,1);
    return a > b+eps && b > c+eps && a > aa+eps && b > bb+eps && c > cc+eps &&
      a-c > aa-cc+eps;
  }
  const crossesThree = x => [5,10,20].every(n => x.o < ma(x,n)-eps && x.c > ma(x,n)+eps);
  function relativeVol(x,n,bigger) {
    const mean = average(x.r,x.i-1,n,5);
    return positive(x.t[5]) && mean > 0 && (bigger ? x.t[5] >= mean*1.5 : x.t[5] <= mean*0.5);
  }
  // Estimate the price limit from the adjusted prior close, rounded in
  // integer cents. In particular, do not compare percentage changes to 10.00.
  // https://www.sse.com.cn/lawandrules/sselawsrules2025/stocks/exchange/c/c_20260424_10816482.shtml
  // https://www.szse.cn/English/services/trading/tradOverview/index.html
  // https://www.szse.cn/lawrules/service/member/t20260630_621404.html
  function atLimit(x,i,sign) {
    if (i < 5 || !/^(?:sh(?:60|68)|sz(?:00|30))\d{4}$/.test(x.id) ||
        /^(?:N|C)|退/i.test(x.name)) return false;
    const board = /^(?:sh68|sz30)/.test(x.id);
    const stBeforeChange = /ST/i.test(x.name) && x.r[i][0] < '2026-07-06';
    const pct = board ? 20 : stBeforeChange ? 5 : 10;
    const prev = Math.round(x.r[i-1][2]*100);
    const target = Math.round(prev*(100+sign*pct)/100);
    return Math.round(x.r[i][2]*100) === (target === prev ? prev + sign : target);
  }

  // Candles: t, y and p stand for today, yesterday and two sessions ago.
  add('dawn_breaks',2,'昨阴今阳，今开不高于昨收，今收越过昨实体中点但低于昨开。',x =>
    x.y[2] < x.y[1] && x.o <= x.y[2] && x.c > (x.y[1]+x.y[2])/2 && x.c < x.y[1]);
  add('up_down_up',3,'连续阳、阴、阳三根，今天收盘高于前天收盘。',x =>
    x.p[2] > x.p[1] && x.y[2] < x.y[1] && x.c > x.o && x.c > x.p[2]);
  add('long_red_show_road',6,'阳线实体至少为开盘价的 3%，收在日内区间上部 25%，成交量至少为前 5 日均量的 1.5 倍。',x =>
    x.c >= x.o*1.03-eps && x.c >= x.l+0.75*(x.h-x.l) && relativeVol(x,5,true));
  add('xianrenzhilu',6,'阳线实体不超开盘价的 2%，上影线至少为实体两倍，今天最高价突破前 5 日高点且收在 5 日线上方。',x =>
    x.c > x.o && x.c <= x.o*1.02+eps && x.h-x.c+eps >= 2*(x.c-x.o) &&
    x.h > extreme(x.r,x.i-1,5,3,true) && x.c > ma(x,5)+eps);
  add('morning_star',3,'前天阴线实体至少 2%，昨天实体不超 1% 且中点不高于前天收盘，今天阳线收过前天实体中点。比例均按各日开盘价算。',x =>
    x.p[2] <= x.p[1]*0.98+eps && Math.abs(x.y[2]-x.y[1]) <= x.y[1]*0.01+eps &&
    (x.y[2]+x.y[1])/2 <= x.p[2]+eps && x.c > x.o && x.c > (x.p[1]+x.p[2])/2);
  add('red_three_solider',3,'连续 3 根阳线，收盘价逐日抬高，后两天开盘都在上一根实体内（含端点）。',x =>
    x.p[2] > x.p[1] && x.y[1] >= x.p[1] && x.y[1] <= x.p[2] && x.y[2] > x.p[2] &&
    x.o >= x.y[1] && x.o <= x.y[2] && x.c > x.y[2]);
  add('zthmq',8,'前 2 至 5 个交易日内曾收涨停，昨收低于那次涨停价，今天回升但仍低于它。涨停按板块比例估算。',x => {
    for (let j = x.i-2; j >= x.i-5; --j) {
      if (atLimit(x,j,1) && x.y[2] < x.c && x.c < x.r[j][2]) return true;
    }
    return false;
  });
  add('hibiscus_out_of_water',20,'一根阳线从下向上穿过今天的 5、10、20 日均线，量至少为前 5 日均量的 1.5 倍。',x =>
    crossesThree(x) && relativeVol(x,5,true));
  add('over_drop_rebound',21,'昨收较此前 20 日（含昨天）的最高收盘价回落至少 15%，今天较昨收反弹至少 3%。',x =>
    x.y[2] <= extreme(x.r,x.i-1,20,2,true)*0.85+eps && x.c >= x.y[2]*1.03-eps);
  add('rise_big_up',2,'今天最低价高于昨天最高价，向上跳空缺口仍在。',x => x.l > x.y[3]);
  add('open_high_close_low',2,'今开高于昨收，今天收盘低于今天开盘。',x => x.o > x.y[2] && x.c < x.o);

  const macdNote = '按 MACD（12、26、9）计算，至少 35 根日线。';
  const golden = x => upCross(macd(x).prev,macd(x).h);
  const divergence = '今天收盘低于此前 20 日最低收盘价，但指标高于该低点当天（并列取最近）。';
  add('macd_golden',35,'DIF 今天从下向上穿过 DEA。'+macdNote,golden);
  add('macd_red_wave',35,'连续 3 根红柱且逐日变长。'+macdNote,x => {
    const m = macd(x);
    return m.before > eps && m.prev > m.before+eps && m.h > m.prev+eps;
  });
  add('macd_bottom_deviate',55,'比较 MACD 的 DIF。'+divergence+'采用 12、26、9，至少 55 根日线。',x =>
    x.newLow && macd(x).dif > macd(x).priorDif+eps);
  add('kdj_golden',10,'KDJ（9、3、3）今天 K 线上穿 D 线。K、D 初值均为 50。',x => kdj(x).golden);
  add('kdj_super_golden',10,'KDJ（9、3、3）今天 K 线上穿 D 线，交叉后两线都在 20 以下。',x =>
    kdj(x).golden && kdj(x).k < 20 && kdj(x).d < 20);
  add('kdj_bottom_deviate',29,'比较 KDJ（9、3、3）的 K 值。'+divergence,x =>
    x.newLow && kdj(x).k > kdj(x).priorK+eps);
  add('rsi_golden',14,'今天 6 日 RSI 上穿 12 日 RSI，采用 Wilder 平滑。',x =>
    upCross(rsi(x,6).old-rsi(x,12).old,rsi(x,6).value-rsi(x,12).value));
  add('rsi_oversold',7,'6 日 RSI 低于 20，采用 Wilder 平滑。',x => rsi(x,6).value < 20);
  add('rsi_bottom_deviate',27,'比较 6 日 RSI（Wilder 平滑）。'+divergence,x =>
    x.newLow && rsi(x,6).value > rsi(x,6).prior+eps);
  add('bias_golden',13,'今天 6 日乖离率上穿 12 日乖离率。乖离率按收盘价相对均线的偏离百分比计算。',x =>
    upCross(bias(x,6,x.i-1)-bias(x,12,x.i-1),bias(x,6,x.i)-bias(x,12,x.i)));
  add('bias_oversold',6,'今天收盘价低于或等于 6 日均价的 94%，即 6 日乖离率不高于 −6%。',x =>
    bias(x,6,x.i) <= -6+eps);
  add('bias_bottom_deviate',26,'比较 6 日乖离率。'+divergence,x =>
    x.newLow && bias(x,6,x.i) > bias(x,6,x.trough)+eps);
  add('wr_oversold',10,'威廉指标用 0 至 100 的正数口径。今天收盘位于最近 10 日高低价区间底部 20% 内，WR 至少为 80。',x => {
    const high = extreme(x.r,x.i,10,3,true), low = extreme(x.r,x.i,10,4,false);
    return high > low && x.c <= low+(high-low)*0.2+eps;
  });
  add('sar_buy_signal',4,'抛物线 SAR 从空头转为多头。用头两日收盘确定初始方向，加速因子从 0.02 起，每次加 0.02，最高 0.2。',sarUp);

  add('one_rise_three_ma',20,'今开低于今天的 5、10、20 日均线，今天收盘高于全部三条线。',crossesThree);
  const longText = '5 日均线高于 10 日，10 日高于 20 日，三线均上升，5 日与 20 日线间距扩大。';
  add('ma_long',21,longText,maLong);
  add('ma_long_boll_bt_mid',21,longText+'同时收盘价今天上穿 20 日布林中轨。',x => maLong(x) && bollBreak(x,'mid',true));
  const bollText = '布林中轨为 20 日均价，上下轨各距中轨 2 倍总体标准差。';
  add('boll_bt_upper',21,'收盘价今天上穿布林上轨。'+bollText,x => bollBreak(x,'upper',true));
  add('boll_bt_mid',21,'收盘价今天上穿布林中轨。'+bollText,x => bollBreak(x,'mid',true));
  add('ma_stick',20,'5、10、20 日均线中的最高值比最低值高不超过 1%。',x => {
    const values = [ma(x,5),ma(x,10),ma(x,20)];
    return Math.max(...values) <= Math.min(...values)*1.01+eps;
  });
  for (const high of [true,false]) {
    const prefix = high ? 'today_newhigh_in_' : 'today_newlow_in_';
    const compare = high ? '最高价高于' : '最低价低于';
    const label = high ? '最高价' : '最低价';
    const hit = (x,v) => positive(v) && (high ? x.h > v : x.l < v);
    for (const [key,n] of [['month',20],['halfyear',120],['year',250]]) {
      add(prefix+key,n+1,'今天'+compare+'此前 '+n+' 个交易日的'+label+'，不含今天。',x =>
        hit(x,extreme(x.r,x.i-1,n,high?3:4,high)));
    }
    add(prefix+'hist',1,'今天'+compare+'上市至昨天的'+label+'。缺少同口径完整历史极值时跳过。',x =>
      hit(x,high ? x.r.allHigh : x.r.allLow));
  }
  for (const rising of [true,false]) {
    const prefix = rising ? 'today_upbreak_ma' : 'today_dnbreak_ma';
    const word = rising ? '上穿' : '下穿';
    const cross = rising ? upCross : downCross;
    for (const n of [5,10,20,60,120,250]) {
      add(prefix+n,n+1,'今天收盘价'+word+' '+n+' 日简单均线，昨天可刚好在线上。',x =>
        cross(x.y[2]-ma(x,n,1),x.c-ma(x,n)));
    }
    for (const [line,name] of [['upper','上轨'],['mid','中轨'],['lower','下轨']]) {
      const key = 'today_boll_'+(rising?'up':'dn')+'break_'+line;
      add(key,21,'今天收盘价'+word+'布林'+name+'，昨日可恰好在轨道上。'+bollText,x => bollBreak(x,line,rising));
    }
  }
  add('today_macd_green_to_red',35,'昨天绿柱，今天红柱，零柱不计。'+macdNote,x =>
    macd(x).prev < -eps && macd(x).h > eps);
  add('today_macd_red_to_green',35,'昨天红柱，今天绿柱，零柱不计。'+macdNote,x =>
    macd(x).prev > eps && macd(x).h < -eps);
  for (const [color,word,sign] of [['red','红',1],['green','绿',-1]]) {
    const prefix = 'today_macd_'+color+'_';
    add(prefix+'expanding',35,'昨天和今天均为'+word+'柱，今天更长。'+macdNote,x =>
      sign*macd(x).prev > eps && sign*(macd(x).h-macd(x).prev) > eps);
    add(prefix+'shrink',35,'昨天和今天均为'+word+'柱，今天更短。'+macdNote,x =>
      sign*macd(x).h > eps && sign*(macd(x).prev-macd(x).h) > eps);
    add(prefix+'knee',35,'最近三根都是'+word+'柱，昨天最长，今天开始收缩。'+macdNote,x => {
      const m = macd(x);
      return sign*m.before > eps && sign*m.h > eps && sign*(m.prev-m.before) > eps && sign*(m.prev-m.h) > eps;
    });
  }
  add('today_macd_golden_cross',35,'今天 DIF 上穿 DEA，昨天可相等。'+macdNote,golden);
  add('today_macd_dead_cross',35,'今天 DIF 下穿 DEA，昨天可相等。'+macdNote,x =>
    downCross(macd(x).prev,macd(x).h));
  add('today_continue_up',4,'连续 3 个交易日收盘价高于前一日。',x =>
    x.c > x.y[2] && x.y[2] > x.p[2] && x.p[2] > x.r[x.i-3][2]);
  add('today_continue_down',4,'连续 3 个交易日收盘价低于前一日。',x =>
    x.c < x.y[2] && x.y[2] < x.p[2] && x.p[2] < x.r[x.i-3][2]);
  const limitText = '按昨收估算，主板 10%（2026 年 7 月 6 日前主板 ST 按 5%），创业板、科创板 20%，四舍五入到分。跳过上市首五日及退市标记，特殊交易日及复权可能有偏差。';
  for (const [word,side,sign] of [['涨','up',1],['跌','down',-1]]) {
    add('today_first_limit'+side,6,'今天收'+word+'停，昨天没有收'+word+'停。'+limitText,x =>
      atLimit(x,x.i,sign) && !atLimit(x,x.i-1,sign));
    add('today_continue_limit'+side,7,'昨天和今天均收'+word+'停。'+limitText,x =>
      atLimit(x,x.i,sign) && atLimit(x,x.i-1,sign));
  }
  for (const [key,n] of [['s',5],['m',20],['l',60]]) {
    const text = '此前 '+n+' 个交易日平均成交量的 ';
    add('today_volume_expanding_'+key,n+1,'今天累计成交量至少为'+text+'1.5 倍。',x => relativeVol(x,n,true));
    add('today_volume_shrinking_'+key,n+1,'今天累计成交量不超过'+text+'一半，盘中未满一天时容易触发。',x => relativeVol(x,n,false));
  }
  function describe(key) {
    return rules[key] ? rules[key].text : '';
  }
  function match(bars,keys,id,name) {
    if (!Array.isArray(bars) || !bars.length || !Array.isArray(keys) || !keys.length) return [];
    const i = bars.length-1;
    const t = bars[i];
    // Do not shift indicator windows over missing or malformed price rows.
    for (let j = 0; j <= i; j++) {
      const b = bars[j];
      if (!b || !positive(b[1]) || !positive(b[2]) || !positive(b[3]) || !positive(b[4]) ||
          b[3] < Math.max(b[1],b[2]) || b[4] > Math.min(b[1],b[2])) return [];
    }
    let trough = i-1;
    if (i >= 20) {
      for (let j = i-2; j >= i-20; --j) if (bars[j][2] < bars[trough][2]) trough = j;
    }
    const x = {r:bars,i,t,y:bars[i-1],p:bars[i-2],o:t[1],c:t[2],h:t[3],l:t[4],
      id,name:name||'',trough,newLow:i >= 20 && t[2] < bars[trough][2],ma:[],boll:[],rsi:[]};
    const result = [];
    for (const key of keys) {
      const rule = rules[key];
      if (rule && bars.length >= rule.min && rule.test(x) && !result.includes(key)) result.push(key);
    }
    return result;
  }
  // Series already validates every bar. MACD needs only adjusted closes.
  function matchMacd(closes, keys) {
    const i = closes.length-1;
    if (i<34 || !closes.every(positive)) return [];
    let trough = i-1;
    for (let j=i-2; j>=i-20; --j) if (closes[j]<closes[trough]) trough=j;
    const x = {closes,i,trough,newLow:closes[i]<closes[trough]};
    return keys.filter(key => key.includes('macd') && rules[key] &&
      closes.length>=rules[key].min && rules[key].test(x));
  }
  root.Technical = Object.freeze({describe,match,matchMacd});
})(typeof globalThis !== 'undefined' ? globalThis : self);
