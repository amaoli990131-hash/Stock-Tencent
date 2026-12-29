'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const {existsSync} = require('node:fs');
const {join} = require('node:path');
require('../app/src/main/assets/technical.js');
require('../app/src/main/assets/strategy.js');
const {fields,dims,presets,groups,describe,run} = globalThis.Strategy;
const packaged = ['factors.json','events.json'].every(file=>existsSync(join(__dirname,'../app/src/main/assets',file)));
const quote = (id,extra={})=>({id,price:10,name:'样本',...extra});
const ids = ['sh600000','sh600001','sz000001','sh688001','sz300001'];
const byId = picks=>Object.fromEntries(picks.map(p=>[p.id,p]));
const eventKeys = ['increase_holding','investor_investigation','major_force',
  'institution_chasing','abnormal_trade_at_dayend','margin_trade'];
const extremes = {date:'2026-12-29',high:[ids[0],ids[1]],low:[ids[2],ids[3]],
  source:'东方财富',rule:'按当日历史极值榜单统计。'};

test('catalog includes all fields, groups and transparent rule descriptions',()=>{
  const events = {rules:Object.fromEntries(eventKeys.map(k=>[k,'测试条件 '+k]))};
  assert.equal(fields.length,14);
  assert.equal(dims.length,4);
  assert.equal(presets.length,4);
  const keys = groups.flatMap(g=>g.items.map(item=>item.key));
  assert.equal(new Set(keys).size,98);
  assert.deepEqual(keys.filter(k=>describe(k,events,extremes).includes('当前不可用')),[]);
  for (const key of keys) assert.ok(describe(key,events,extremes).length>7,key);
  for (const key of eventKeys) assert.ok(describe(key,events).includes(events.rules[key]));
  assert.match(describe('graham'),/本地风格/);
  assert.equal(describe('unknown'),'');
});
test('quote capitalization is in 100 million yuan, cash and sales TTM in yuan, dividend per share uses latest announcement',()=>{
  const f = {salesTTM:5e9,flowTTM:3e9,rev:23,profit:15.5,roe:10,gross:30,cash:1.2,dividend:0.4,dividendTTM:0.8};
  const q = quote(ids[0],{pe:10,pb:1.2,cap:300,pct:-0.5,turnover:0.4,amount:1.2e9});
  const out = run([q],{}, {data:{[q.id]:f}});
  assert.equal(out.count,1);
  assert.deepEqual(out.picks[0].metrics,{pe:10,pb:1.2,ps:6,mktcap:300,roe:10,gross:30,cash:1.2,
    rev_yoy:23,np_yoy:15.5,pcf:10,div:4,chg:-0.5,turnover:0.4,amount:12});
  assert.equal(out.picks[0].score,50);
  assert.equal(out.picks[0].reasons.length,3);
  assert.ok(out.picks[0].risk);
  for(const p of presets) {
    const expected = p.id==='quality_growth'?0:1;
    assert.equal(run([q],p,{data:{[q.id]:f}}).count,expected,p.name);
  }
});
test('inverse multiples rank only positive values, use midranks on ties, and never reward losses',()=>{
  const quotes = ids.map((id,i)=>quote(id,{pe:[10,20,20,-2,null][i]}));
  const ranked = run(quotes,{weights:{value:100}});
  assert.deepEqual(ranked.picks.map(row=>row.score),[100,25,25,0,null]);
  const incomplete = ranked.picks[4];
  assert.ok(Object.values(incomplete.metrics).every(v=>v===null));
  assert.deepEqual(incomplete.dims,{value:null,quality:null,growth:null,cashflow:null});
  assert.equal(run(quotes,{filters:{pe:[null,0]}}).count,1);
  assert.equal(run(quotes,{filters:{pe:[null,null]}}).count,5);
  assert.equal(run(quotes,{filters:{pe:[20,20]}}).count,2);
  const negative = run([quote(ids[0],{cap:50})],{},
    {data:{[ids[0]]:{flowTTM:-10000,salesTTM:-20000,roe:-5,cash:2}}}).picks[0];
  assert.equal(negative.dims.value,0);
  assert.equal(negative.dims.cashflow,0);
  assert.equal(negative.dims.quality,25);
});
test('cash weight can reverse valuation order, missing dimensions are skipped without imputation',()=>{
  const quotes = [quote(ids[0],{pe:10,cap:1}),quote(ids[1],{pe:20,cap:1})];
  const f = {data:{[ids[0]]:{flowTTM:1e6,dividend:0.1},[ids[1]]:{flowTTM:2e6,dividend:0.2}}};
  const cash = run(quotes,{weights:{cashflow:75,value:25,quality:30}},f).picks;
  assert.equal(cash[0].id,ids[1]);
  assert.deepEqual(cash.map(p=>p.score),[75,25]);
  assert.equal(run(quotes,{weights:{value:1}},f).picks[0].id,ids[0]);
  assert.equal(run(quotes,{weights:{value:0}},f).picks[0].score,null);
  const filtered = run(quotes,{weights:{value:1},filters:{pe:[20,20]}},f);
  assert.equal(filtered.picks[0].score,0,'reference set is whole market, not just the single match');
});
test('main, STAR and ChiNext filters, exclusions, duplicates and empty selections',()=>{
  const q = ids.map(id=>quote(id,{pe:11}));
  q.push(quote('sh000001'),quote('sh510300'),quote('sh600111',{name:'*ST 样本'}),q[0]);
  assert.equal(run(q,{board:'all',excludeST:true}).count,5);
  assert.equal(run(q,{board:'main',excludeST:false}).count,4);
  assert.equal(run(q,{board:'star'}).picks[0].id,'sh688001');
  assert.equal(run(q,{board:'growth'}).picks[0].id,'sz300001');
  assert.equal(run(q,{board:'all',keys:[],op:'OR'}).count,5);
  assert.equal(run(q,{filters:{unknown:[1,2]}}).count,0);
  assert.equal(run(null,{}).count,0);
});
test('AND / OR operate on full sets before returning only ten, individual counts precede intersection',()=>{
  const quotes = Array.from({length:260},(_,i)=>quote('sh'+(600000+i),{pe:i+1,amount:i*1e8}));
  const keys = ['major_force','increase_holding'];
  const e = {data:{}};
  quotes.forEach((q,i)=>e.data[q.id]={major_force:i<=150?12:0,increase_holding:i>=150?550:0});
  const both = run(quotes,{keys,op:'AND'},null,e);
  assert.deepEqual(both.counts,{major_force:151,increase_holding:110});
  assert.equal(both.count,1);
  assert.equal(both.picks[0].id,quotes[150].id);
  assert.deepEqual(both.picks[0].hits,keys);
  const either = run(quotes,{keys,op:'OR'},null,e);
  assert.equal(either.count,260);
  assert.equal(either.picks.length,10);
  assert.equal(either.picks[0].id,quotes[0].id);
  const filtered = run(quotes,{keys,op:'OR',filters:{amount:[150,null]}},null,e);
  assert.deepEqual(filtered.counts,{major_force:1,increase_holding:110});
});
test('technical rules combine with local financial and event matches, no fabricated lifetime extrema',()=>{
  const q = [quote(ids[0],{pe:9,pb:1.5}),quote(ids[1],{pe:10,pb:1.3})];
  const bars = Array.from({length:21},(_,i)=>['2026-12-'+(i+1),10,10,10,10,100]);
  bars.allHigh = 8;
  const history = {[ids[0]]:bars};
  const f = {data:{[ids[0]]:{roe:15},[ids[1]]:{roe:19}}};
  const e = {data:{[ids[0]]:{major_force:100}}};
  const keys = ['ma_stick','pb_roe','major_force'];
  const result = run(q,{keys,op:'AND'},f,e,history);
  assert.equal(result.coverage,1);
  assert.equal(result.count,1);
  assert.deepEqual(result.picks[0].hits,keys);
  assert.deepEqual(result.counts,{ma_stick:1,pb_roe:2,major_force:1});
  assert.equal(run(q,{keys:['today_newhigh_in_hist']},f,e,history).count,0);
  assert.equal(run(q,{keys:['ma_stick']},f,e).count,0);
});
test('thirteen self-defined fundamental, style and composite formulas require actual inputs',()=>{
  const q = ids.map((id,i)=>quote(id,{pe:10+i,pb:1+i,cap:500,pct:2-i}));
  const data = {};
  q.forEach((x,i)=>data[x.id]={rev:30-5*i,profit:40-7*i,industry:'白酒Ⅱ',roe:20-i,
    salesTTM:1e10/(i+1),flowTTM:1e10/(i+1),gross:50-i,cash:1.5-i/10,dividend:0.5-i/10,forecast:5-i});
  const keys = ['big_cap','pb_roe','high_dividend','food_beverage','profit_preannounce','buffet',
    'trinity','davis','graham','fisher','golden_strategy'];
  for(const key of keys){
    const result=run(q,{keys:[key]},{data});
    assert.ok(byId(result.picks)[ids[0]],key);
    assert.equal(run(q,{keys:[key]}).count,0,key);
  }
  data[ids[0]].industry='小家电';
  q[0].pct=-1;
  assert.equal(run(q,{keys:['household_appliances','derryman']},{data}).count,1);
});
test('lifetime extrema use only same-date membership and never read rolling history',()=>{
  const keys = ['today_newhigh_in_hist','today_newlow_in_hist'];
  const q = ids.map((id,i)=>quote(id,{time:i%2?'20261228150003':'20261229110002'}));
  const history = new Proxy({},{get(){throw Error('extrema must not fetch rolling bars');}});
  const execute = (data,quotes=q)=>run(quotes,{keys,op:'OR'},null,null,history,data);
  const out = execute(extremes);
  assert.equal(out.count,2);
  assert.equal(out.coverage,0);
  assert.deepEqual(out.counts,{today_newhigh_in_hist:1,today_newlow_in_hist:1});
  assert.deepEqual(byId(out.picks)[ids[0]].hits,[keys[0]]);
  assert.deepEqual(byId(out.picks)[ids[2]].hits,[keys[1]]);
  for(const key of keys){
    const description = describe(key,null,extremes);
    for(const s of ['2026-12-29','东方财富','2 只',extremes.rule,'同一交易日']) assert.ok(description.includes(s));
    assert.match(describe(key),/不可用/);
  }
  assert.equal(execute({...extremes,high:null}).count,1);
  assert.equal(execute({...extremes,date:'2026-12-30'}).count,0);
  assert.equal(execute({...extremes,date:'2026-02-30'},[quote(ids[0],{time:'20260230110000'})]).count,0);
  assert.equal(execute(null).count,0);
  for(const time of [undefined,'20261229','20261229259999','2026-12-29T10:00:00Z']){
    assert.equal(execute(extremes,[quote(ids[0],{time})]).count,0);
  }
  const bars = Array.from({length:20},()=>['2026-12-29',10,10,10,10,100]);
  const combo = run(q,{keys:[keys[0],'ma_stick'],op:'AND'},null,null,{[ids[0]]:bars},extremes);
  assert.equal(combo.count,1);
  assert.deepEqual(combo.picks[0].hits,[keys[0],'ma_stick']);
});
test('lazy history is read once per eligible symbol and consumed before the next getter',()=>{
  const q = [quote(ids[0],{pe:9}),quote(ids[1],{pe:11}),quote(ids[2],{pe:50}),quote(ids[3],{pe:8})];
  const history = {}, reads = [];
  // Reuse a buffer to make deferred evaluation fail deterministically.
  const buffer = [];
  for (const id of ids) Object.defineProperty(history,id,{get(){
    reads.push(id);
    const close = id===ids[0]?11:9;
    buffer[0] = ['2026-12-28',10,10,10,10,100];
    buffer[1] = ['2026-12-29',close,close,close,close,100];
    return buffer;
  }});
  const config = {board:'main',filters:{pe:[0,20]}};
  assert.equal(run(q,config,null,null,history).coverage,0);
  assert.equal(run(q,{...config,keys:['today_newhigh_in_hist']},null,null,history).coverage,0);
  assert.deepEqual(reads,[]);
  const result = run(q,{...config,keys:['rise_big_up','ma_stick'],op:'OR'},null,null,history);
  assert.deepEqual(reads,ids.slice(0,2));
  assert.equal(result.coverage,2);
  assert.deepEqual(result.picks.map(p=>p.id),[ids[0]]);
});
test('packaged records support all event sets and financial units on a synthetic quote universe',
  {skip:packaged ? false : 'Optional market snapshots not bundled'},()=>{
  const factors = require('../app/src/main/assets/factors.json');
  const events = require('../app/src/main/assets/events.json');
  for (const key of eventKeys) assert.ok(describe(key,events).includes(events.rules[key]));
  const q = Object.keys(factors.data).map(id=>quote(id,{cap:300,pe:12,pb:1.2,amount:1e8}));
  const output = run(q,{keys:eventKeys,op:'OR'},factors,events);
  assert.equal(output.picks.length,10);
  for (const key of eventKeys) {
    const expected = q.filter(row=>events.data[row.id] && events.data[row.id][key]>0).length;
    assert.equal(output.counts[key],expected,key);
  }
  const first=q.find(x=>factors.data[x.id].dividend>0);
  const m=run([first],{},factors,events).picks[0].metrics;
  assert.equal(m.div,factors.data[first.id].dividend*100/first.price);
  assert.equal(m.ps,first.cap*1e8/factors.data[first.id].salesTTM);
  assert.equal(m.pcf,first.cap*1e8/factors.data[first.id].flowTTM);
});
