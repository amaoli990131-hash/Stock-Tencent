'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
require('../app/src/main/assets/technical.js');
const {describe,match} = globalThis.Technical;

// Synthetic daily bars, oldest first. The last quote may be a partial day.
// Prices and volumes in a fixture use a single consistent adjustment and unit.
const bar = (o,c=o,h=Math.max(o,c),l=Math.min(o,c),v=100) => [o,c,h,l,v];
const flat = (n,c=10) => Array(n).fill(c);
function rows(values) {
  return values.map((v,i) => [
    new Date(Date.UTC(2026,0,i+1)).toISOString().slice(0,10),
    ...(Array.isArray(v) ? v : bar(v))
  ]);
}
const cases = [];
function example(keys,values,extra) {
  cases.push({keys:keys.split(' '),r:Object.assign(rows(values),extra)});
}
example('dawn_breaks',[bar(11,10),bar(9.9,10.7)]);
example('up_down_up',[bar(10,11),bar(11,10.5),bar(10.5,11.1)]);
example('long_red_show_road one_rise_three_ma hibiscus_out_of_water',
  [...flat(20),bar(9.9,10.4,10.45,9.8,150)]);
example('xianrenzhilu',[...flat(5),bar(10,10.1,10.35)]);
example('morning_star',[bar(11,10),bar(9.9,9.89),bar(10,10.6)]);
example('red_three_solider',[bar(10,10.2),bar(10.1,10.3),bar(10.2,10.4)]);
example('zthmq',[...flat(5),11,10.5,10.7]);
example('over_drop_rebound',[...flat(19),8.5,8.8]);
example('rise_big_up',[10,11]);
example('open_high_close_low',[10,bar(10.3,10.1)]);

// EMA(12) - EMA(26), 9-period signal, first close seed. Both MACD aliases
// include a previous zero, whereas a flip in bar colour requires non-zero bars.
example('macd_golden today_macd_green_to_red today_macd_golden_cross',[...flat(36),9,11]);
example('today_macd_red_to_green today_macd_dead_cross',[...flat(36),11,9]);
example('macd_red_wave today_macd_red_expanding today_continue_up',[...flat(36),11,12,13]);
example('today_macd_green_expanding today_continue_down',[...flat(36),9,8,7]);
example('today_macd_red_knee today_macd_red_shrink',[...flat(36),11,12,10]);
example('today_macd_green_knee today_macd_green_shrink',[...flat(36),9,8,10]);

// Compare close to the prior 20-session trough, then compare DIF, K(9,3,3),
// Wilder RSI(6), BIAS(6) to their readings on the actual trough day.
example('macd_bottom_deviate kdj_bottom_deviate rsi_bottom_deviate bias_bottom_deviate '+
  'bias_golden bias_oversold rsi_oversold wr_oversold',[...flat(40,12),11,10,9,8,...flat(17),7.9]);
example('kdj_golden kdj_super_golden rsi_golden',
  [...flat(20),...Array.from({length:12},(_,i)=>10-i*0.1),9.1]);
example('sar_buy_signal',[10,9,8,7,11]); // SAR acceleration 0.02 to 0.2
example('ma_long ma_long_boll_bt_mid',[...flat(10,9),...flat(5),...flat(4,11),9,12]);
example('ma_stick',flat(20));
for (const [dir,extreme,last] of [['up','high',11],['dn','low',9]]) {
  const maKeys = [5,10,20,60,120,250].map(n=>'today_'+dir+'break_ma'+n);
  const newKeys = ['month','halfyear','year','hist'].map(k=>'today_new'+extreme+'_in_'+k);
  example([...maKeys,...newKeys].join(' '),[...flat(250),last],{allHigh:10.5,allLow:9.5});
}
// A jump between two outliers crosses all three rolling Bollinger bands.
// Midline SMA(20), outer lines two population standard deviations away.
example('boll_bt_upper boll_bt_mid today_boll_upbreak_upper today_boll_upbreak_mid today_boll_upbreak_lower',
  [...flat(20),9,11]);
example('today_boll_dnbreak_upper today_boll_dnbreak_mid today_boll_dnbreak_lower',[...flat(20),11,9]);
example('today_first_limitup',[...flat(5),11]);
example('today_first_limitdown',[...flat(5),9]);
example('today_continue_limitup',[...flat(5),11,12.1]);
example('today_continue_limitdown',[...flat(5),9,8.1]);
for (const [action,volume] of [['expanding',150],['shrinking',50]]) {
  example(['s','m','l'].map(k=>'today_volume_'+action+'_'+k).join(' '),
    [...flat(60),bar(10,10,10,10,volume)]);
}
const keys = cases.flatMap(x=>x.keys);
test('MACD close-only path agrees with the full OHLCV path',()=>{
  const requested=keys.filter(k=>k.includes('macd'));
  for (const {r} of cases) {
    const closes=Float64Array.from(r,row=>row[2]);
    assert.deepEqual(Technical.matchMacd(closes,requested),match(r,requested));
  }
});

test('every one of the 79 Android rules is described and has a positive example', () => {
  assert.equal(new Set(keys).size,79);
  for (const {keys:expected,r} of cases) {
    const hits = match(r,keys,'sh600036','样本银行');
    for (const key of expected) {
      assert.ok(describe(key).length>8,key);
      assert.ok(hits.includes(key),key);
      assert.deepEqual(match(r,[key,key],'sh600036','样本银行'),[key],key);
    }
  }
});
test('unknown keys, empty data and malformed candles yield no invented signals', () => {
  assert.equal(describe('missing'),'');
  assert.deepEqual(match(rows(flat(260)),['missing','__proto__','constructor']),[]);
  for (const r of [[],null,[null],rows([10,bar(11,12,10,9)]),rows([10,NaN])]) {
    assert.deepEqual(match(r,keys,'sh600036','样本银行'),[]);
  }
});
test('flat series has no crosses, no oversold indicators and no strict highs/lows', () => {
  assert.deepEqual(match(rows(flat(260,10.12)),keys,'sz300750','样本'),['ma_stick']);
  const prevZero = rows([...flat(34),11]);
  const signals = ['today_macd_green_to_red','today_macd_golden_cross'];
  assert.deepEqual(match(prevZero,signals),['today_macd_golden_cross']);
  assert.deepEqual(match(prevZero.slice(1),signals),[]);
});
test('year highs need 250 prior bars, lifetime extrema require a trusted input', () => {
  const r = rows([...flat(249),11]);
  const highs = ['today_newhigh_in_hist','today_upbreak_ma250','today_newhigh_in_year'];
  assert.deepEqual(match(r,highs),[]);
  r.allHigh = 10.9;
  assert.deepEqual(match(r,highs),['today_newhigh_in_hist']);
  r.allHigh = 11;
  assert.deepEqual(match(r,highs),[]);
  assert.deepEqual(match(rows([...flat(250),11]),highs),highs.slice(1));
});
test('estimate board price limits in cents, exclude first five bars, distinguish single and repeated hits', () => {
  const signals = ['today_first_limitup','today_continue_limitup'];
  const check = (prices,id='sz000001',name='样本')=>match(rows(prices),signals,id,name);
  assert.deepEqual(check([...flat(4),11]),[]);
  assert.deepEqual(check([...flat(5,10.05),11.06]),[signals[0]]);
  assert.deepEqual(check([...flat(5,10.05),11.05]),[]);
  assert.deepEqual(check([...flat(5),11,12.1]),[signals[1]]);
  for (const id of ['sz300750','sh688981']) {
    assert.deepEqual(check([...flat(5),11],id),[]);
    assert.deepEqual(check([...flat(5),12],id),[signals[0]]);
  }
  assert.deepEqual(check([...flat(5),11],'sh600000','退市样本'),[]);
  assert.deepEqual(check([...flat(5),11],'sh600000','N样本'),[]);
  assert.deepEqual(check([...flat(5),11],'sh510300'),[]);
  const st = rows([...flat(5),10.5]);
  assert.deepEqual(match(st,signals,'sz000001','*ST样本'),[signals[0]]);
  st[5][0] = '2026-07-06';
  assert.deepEqual(match(st,signals,'sz000001','*ST样本'),[]);
  st[5] = ['2026-07-06',...bar(11)];
  assert.deepEqual(match(st,signals,'sz000001','*ST样本'),[signals[0]]);
});
test('volume compares cumulative volume against prior sessions only, never treats missing as zero', () => {
  const signals = ['today_volume_expanding_s','today_volume_shrinking_s'];
  for (const volume of [0,null,NaN,149,51]) {
    assert.deepEqual(match(rows([...flat(5),bar(10,10,10,10,volume)]),signals),[]);
  }
  assert.deepEqual(match(rows([...flat(4),bar(10,10,10,10,200)]),signals),[]);
  assert.deepEqual(match(rows([...flat(5),bar(10,10,10,10,150)]),signals),[signals[0]]);
});
