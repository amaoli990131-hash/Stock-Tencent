'use strict';
const test=require('node:test');
const assert=require('node:assert/strict');
require('../app/src/main/assets/beginner.js');
const {trend,screen,horizon}=globalThis.Beginner;
const closes=()=>Float64Array.from({length:121},(_,i)=>10+i/20);
const quote=(id,changes={})=>({id,name:'样本',price:16,pe:30,amount:2e8,pct:2,...changes});
const fin=(industry,changes={})=>({industry,rev:20,profit:30,roe:10,flowTTM:12345,...changes});
function run(items){
  const data={},history={},rows=[];
  items.forEach(([q,f,c],i)=>{
    const id=q?.id||'sh'+(600000+i);
    rows.push(quote(id,q));
    data[id]=fin('行业'+i,f);
    history[id]=c||closes();
  });
  return screen(rows,{data},history);
}
test('drawdown uses an earlier peak only, and rejects short/invalid histories',()=>{
  assert.equal(trend(closes()).drawdown,0);
  const a=closes();
  a[0]=20;a[1]=10;
  assert.equal(trend(a).drawdown,50);
  assert.equal(run([[{}, {},a]]).count,1);
  a[1]=9.99;
  assert.equal(run([[{}, {},a]]).count,0);
  assert.equal(trend(a.slice(1)),null);
  a[1]=NaN;
  assert.equal(trend(a),null);
});
test('eligibility gates are never relaxed to fill an empty list',()=>{
  const badQuotes=[{price:17},{name:'*ST示例'},{amount:99999999},{pe:0},{pe:80.01},{pct:9.5}];
  const badFactors=[{industry:''},{rev:9.99},{profit:14.99},{flowTTM:-1},{roe:0},{rev:null}];
  assert.deepEqual(run([...badQuotes.map(q=>[q]),...badFactors.map(f=>[{},f])]).picks,[]);
  const down=closes().reverse();
  assert.equal(run([[{price:down.at(-1)}, {},down]]).count,0);
});
test('all qualifying names remain ranked by score, amount and ID even within one industry',()=>{
  const result=run([[{},{industry:'A'}],[{},{industry:'A',profit:60}],[{amount:3e8}],[],[]]);
  assert.equal(result.count,5);
  assert.deepEqual(result.picks.map(p=>p.id),['sh600001','sh600002','sh600000','sh600003','sh600004']);
  assert.equal(run([[{},{industry:'A'}],[{},{industry:'A'}]]).picks.length,2);
});
test('boards follow market prefixes, while missing calendar baselines remain unavailable',()=>{
  const ids=['sh600000','sz000001','sz301261','sh688001','bj920001'];
  const {picks}=run(ids.map(id=>[{id}]));
  assert.deepEqual(ids.map(id=>picks.find(p=>p.id===id).board),
    ['沪市主板','深市主板','创业板','科创板','北交所']);
  assert.ok(picks.every(p=>p.mtd===null&&p.ytd===null));
});
test('consecutive up days include the latest price, stop at flats and do not inherit floating-point noise',()=>{
  const c=closes();
  assert.equal(trend(c).streak,120);
  c[117]=c[116];
  assert.equal(trend(c).streak,3);
  c[119]=16;
  assert.equal(trend(c).streak,0);
  c[119]=16-Number.EPSILON*8;
  assert.equal(trend(c).streak,0);
  c[119]=16.5;
  assert.equal(trend(c).streak,0);
  c[119]=15.5;
  const row=run([[{}, {},Object.assign(c,{mtd:0,ytd:-5})]]).picks[0];
  assert.equal(row.streak,1);
  assert.equal(row.mtd,0);
  assert.equal(row.ytd,-5);
});
test('board and metric controls preserve all rows, stable ties and missing values last',()=>{
  const picks=[
    {board:'创业板',mtd:1,ytd:null,streak:2},
    {board:'科创板',mtd:1,ytd:-7,streak:0,flow:-200},
    {board:'创业板',mtd:-5,ytd:15,streak:3,flow:0}
  ];
  const order=(key,board='')=>Beginner.list(picks,board,key).map(p=>p.streak);
  assert.deepEqual(order('mtd'),[2,0,3]);
  assert.deepEqual(order('flow'),[3,0,2]);
  assert.deepEqual(order('ytd'),[3,0,2]);
  assert.deepEqual(order('streak','创业板'),[3,2]);
  assert.deepEqual(order('score'),[2,0,3]);
});
test('holding horizon is six calendar months capped at the last day of the month',()=>{
  assert.equal(horizon('2026-12-29'),'2027-06-29');
  assert.equal(horizon('2027-08-31'),'2028-02-29');
  assert.equal(horizon('2026-08-30'),'2027-02-28');
});
