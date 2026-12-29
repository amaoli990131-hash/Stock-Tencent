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
    const id='sh'+(600000+i);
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
test('growth affects order, ties use amount then ID, show at most three industries',()=>{
  const result=run([[{},{industry:'A'}],[{},{industry:'A',profit:60}],[{amount:3e8}],[],[]]);
  assert.equal(result.count,5);
  assert.deepEqual(result.picks.map(p=>p.id),['sh600001','sh600002','sh600003']);
  assert.equal(run([[{},{industry:'A'}],[{},{industry:'A'}]]).picks.length,1);
});
test('holding horizon is six calendar months capped at the last day of the month',()=>{
  assert.equal(horizon('2026-12-29'),'2027-06-29');
  assert.equal(horizon('2027-08-31'),'2028-02-29');
  assert.equal(horizon('2026-08-30'),'2027-02-28');
});
