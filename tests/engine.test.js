'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
require('../app/src/main/assets/engine.js');
const {rank, status, isTrading, isStock, rules} = globalThis.Engine;
const q = {
  id:'sh600036', name:'样本银行', price:10.1, prev:10, open:10, high:10.12, low:9.9,
  pct:1, amount:1e9, turnover:0.5, pe:10, pb:0.9, cap:900, time:'20261229100000'
};
function bj(text) { return Date.parse(text + '+08:00'); }
function state(now, time) { return status([{...q, time}], bj(now)).state; }
const modes = ['balanced','trend','value'];
const now = bj('2026-12-29T10:00');
const atTen = (quotes, mode) => rank(quotes, mode, now);

test('mainland Shanghai and Shenzhen A-shares without a fixed sample', () => {
  for (const id of ['sh600036','sh601186','sh605001','sh688981','sz000001','sz003000','sz301002']) {
    assert.equal(isStock(id),true);
    assert.equal(atTen([{...q,id}])[0].id,id);
  }
  for (const id of ['sh000001','sh510300','sz399001','sz200003','bj920001','sz688001','sh60','sh6000000']) {
    assert.equal(isStock(id),false);
    assert.deepEqual(atTen([{...q,id}]),[]);
  }
});

test('uses Shanghai time, including holidays and weekends', () => {
  for (const t of ['09:30','11:29','13:00','14:59']) assert.ok(isTrading(bj('2026-12-29T'+t)));
  for (const t of ['09:25','11:30','12:59','15:00']) assert.ok(!isTrading(bj('2026-12-29T'+t)));
  for (const day of ['2026-10-01','2026-12-26','2027-01-01','2027-02-09','2027-10-07']) {
    assert.equal(isTrading(bj(day+'T10:00')),false);
  }
  assert.equal(isTrading(bj('2027-10-08T10:00')),true);
});

test('status rejects bad timestamps, stale ticks and future data', () => {
  const now = bj('2026-12-29T10:02');
  assert.deepEqual(status([q], now),{state:'live',time:q.time,count:1,label:'交易中'});
  assert.equal(status([q],now+1).state,'stale');
  assert.equal(status([q],now-140000).state,'stale');
  assert.equal(status(null).state,'empty');
  assert.equal(status([]).count,0);
  for (const time of [null,'','20261229','20260231100000','20261229092500',
                      '20261229106000','20261226100000','20270101100000']) {
    assert.equal(status([{...q,time}],now).state,'empty');
  }
});

test('midday and close are reviews only after the session has ended', () => {
  assert.equal(state('2026-12-29T12:18','20261229113003'),'break');
  assert.equal(state('2026-12-29T12:18','20261229102800'),'stale');
  assert.equal(state('2026-12-29T13:00','20261229125955'),'stale');
  assert.equal(state('2026-12-29T15:51','20261229145000'),'stale');
  assert.equal(state('2026-12-29T15:51','20261229145957'),'closed');
  assert.equal(state('2026-12-29T15:51','20261229150001'),'closed');
  assert.equal(state('2026-12-29T08:35','20261228150000'),'closed');
  assert.equal(state('2026-12-29T08:35','20261225150000'),'stale');
  assert.equal(state('2027-02-14T13:15','20270204150001'),'closed');
  assert.equal(state('2027-02-15T09:31','20270204150001'),'stale');
});

test('coverage counts each stock once, excluding indices, lagging and future prices', () => {
  const data = [null, q, q, {...q,time:'20261229095238'}, {...q,id:'sh000001'},
    {...q,id:'sh600519',time:'20261229095759'}, {...q,id:'sh601398',time:'20261229095800'},
    {...q,id:'sz000001',time:'20261228150000'}, {...q,id:'sz300750',amount:0},
    {...q,id:'sh601899',time:'20261229110111'}];
  assert.equal(status(data,now).count,2);
  assert.deepEqual(atTen(data).map(x=>x.id),['sh600036','sh601398']);
  assert.deepEqual(rank(data,'balanced',now+5000).map(x=>x.id),['sh600036']);
  assert.deepEqual(rank(data,'balanced',now+121000),[]);
  const close = [{...q,time:'20261229145959'}, {...q,id:'sh600519',time:'20261229150601'}];
  assert.equal(status(close,bj('2026-12-29T16:00')).count,2);
  assert.equal(rank(close,'value',bj('2026-12-29T16:00')).length,2);
  assert.equal(rank(close,'value',bj('2026-12-30T10:00')).length,0);
});

test('no picks for anomalous, absent, suspended or risk-marked quotes', () => {
  for (const overrides of [
    {id:'sh510300'}, {name:''}, {name:'*ST测试'}, {name:' 退市样本'}, {name:'XD测试'},
    {price:0}, {open:null}, {high:10.05}, {low:NaN}, {pct:null}, {pct:3},
    {amount:19999999}, {amount:Infinity}, {amount:null}, {low:9.1},
    {price:10.7,high:10.71,pct:7}, {price:9.3,low:9.2,pct:-7}
  ]) {
    for (const mode of modes) assert.deepEqual(atTen([{...q,...overrides}], mode),[]);
  }
});

test('each mode uses its own criteria and provides readable score context', () => {
  for (const mode of modes) {
    const item = atTen([q],mode)[0];
    assert.equal(item.id, q.id);
    assert.ok(Number.isInteger(item.score*10) && item.score >= 0 && item.score <= 100);
    assert.equal(item.reasons.length,3);
    assert.ok(item.risk.length > 5);
    assert.match(rules(mode),/不代表上涨概率/);
  }
  const missing = {...q,pe:null,pb:null};
  assert.equal(atTen([missing],'balanced').length,1);
  assert.equal(atTen([missing],'trend').length,1);
  for (const part of [missing,{pe:-1},{pe:0},{pe:25.01},{pb:0},{pb:null},{pb:3.1}])
    assert.deepEqual(atTen([{...q,...part}],'value'),[]);
  assert.deepEqual(atTen([{...q,open:10.11}],'trend'),[]);
  assert.deepEqual(atTen([{...q,high:10.3}],'trend'),[]);
  assert.deepEqual(atTen([{...q,high:10.6}],'balanced'),[]);
  assert.equal(atTen([{...q,price:10.5,high:10.6,pct:5}],'trend').length,1);
});

test('full list at scale, descending score, then amount, ten results, no input mutation', () => {
  const data = Array.from({length:5600}, (_,i) => Object.freeze({...q,id:'sh'+(600000+i),amount:2e7+i*1e6}));
  for (const mode of modes) {
    const result = atTen(Object.freeze(data),mode);
    assert.deepEqual(atTen([...data].reverse(),mode),result);
    assert.equal(result.length,10);
    for (let i=1; i<result.length; i++) assert.ok(result[i-1].score >= result[i].score);
    assert.deepEqual(result.map(x=>x.id),data.slice(-10).reverse().map(x=>x.id));
  }
  const best = {...q,id:'sz000001',pe:2,amount:1.8e9};
  assert.equal(atTen([...data,best],'value')[0].id,best.id);
});
