(()=>{
'use strict';
const $ = s => document.querySelector(s);
const app=$('#app'), layer=$('#layer'), nav=$('#nav');
const fmt=(x,n=2)=>Number.isFinite(x)?x.toFixed(n):'—';
const pct=x=>Number.isFinite(x)?(x>0?'+':'')+fmt(x)+'%':'—';
const cash=x=>Number.isFinite(x)?(Math.abs(x)>=1e8?fmt(x/1e8)+'亿':Math.abs(x)>=1e4?fmt(x/1e4)+'万':fmt(x)):'—';
const cls=x=>x>0?'pos':x<0?'neg':'flat';
const cnDate=()=>new Date(Date.now()+28800000).toISOString().slice(0,10);
const stamp=t=>t?t.slice(4,6)+'-'+t.slice(6,8)+' '+t.slice(8,10)+':'+t.slice(10,12)+':'+t.slice(12,14):'等待更新';
const escape=s=>String(s??'').replace(/[<>&"']/g,c=>({'<':'&lt;','>':'&gt;','&':'&amp;','"':'&quot;',"'":'&#39;'}[c]));
const get=(key,def)=>{try{return JSON.parse(localStorage.getItem(key))??def}catch{return def}};
function put(key,value){try{localStorage.setItem(key,JSON.stringify(value));return true}catch{return false}}
const fetchJSON=async url=>{
  const res=await fetch(url,{cache:'no-store'});
  if(!res.ok)throw Error('请求未完成');
  return res.json();
};
const baseIndex={sh000001:'上证指数',sz399001:'深证成指',sz399006:'创业板指'};
const funds={sh510300:'沪深300ETF',sh510050:'上证50ETF',sh510500:'中证500ETF',sh512100:'中证1000ETF',sz159915:'创业板ETF',sh588000:'科创50ETF',sh512880:'证券ETF',sh512660:'军工ETF',sh512480:'半导体ETF',sh512690:'酒ETF'};

const pages={home:'首页',market:'行情',settings:'策略',watch:'自选',diary:'复盘'};
const icons={
  home:'M3 10 12 3 21 10V20A1 1 0 0 1 20 21H4A1 1 0 0 1 3 20Z M9 16H15',
  market:'M5 4V8M5 16V20M3 8H7V16H3ZM12 2V5M12 13V17M10 5H14V13H10ZM19 7V11M19 19V22M17 11H21V19H17Z',
  watch:'M12 2.6 15 8.7 21.8 9.7 16.9 14.5 18.1 21.2 12 18 5.9 21.2 7.1 14.5 2.2 9.7 9 8.7Z',
  diary:'M5 3H18Q20 3 20 5V21H6Q4 21 4 19V5Q4 3 5 3ZM5 17H20M9 8H15M9 12H13',
  search:'M18 10.5A7.5 7.5 0 1 1 3 10.5A7.5 7.5 0 1 1 18 10.5ZM16 16L21 21',
  refresh:'M20 9A8.5 8.5 0 0 0 4.5 7M20 4V9H15M4 15A8.5 8.5 0 0 0 19.5 17M4 20V15H9',
  back:'M15 5 8 12 15 19', next:'M9 5 16 12 9 19', close:'M6 6 18 18M18 6 6 18',
  info:'M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12ZM12 11V16M12 7.7V8',
  risk:'M11 4Q12 2 13 4L22 19Q22 20.5 20 20.5H4Q2 20.5 2 19ZM12 10V14M12 17V17.1',
  plus:'M12 4V20M4 12H20',edit:'M4 16 16 4Q17 3 18 4L20 6Q21 7 20 8L8 20 3 21ZM14 6 18 10',
  list:'M9 6H21M9 12H21M9 18H21M3 6H4M3 12H4M3 18H4',
  arrow:'M5 17 11 11 15 15 21 7M15 7H21V13',
  pulse:'M2 12H7L10 5L14 19L17 12H22',
  check:'M4 12 10 18 20 6',
  timer:'M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12ZM12 7V12L15 14',
  settings:'M4 7H12M16 7H20M4 17H8M12 17H20M16 7A2 2 0 1 1 12 7A2 2 0 1 1 16 7ZM12 17A2 2 0 1 1 8 17A2 2 0 1 1 12 17Z'
};
function icon(k,d=21,fill=false){
  return `<svg width="${d}" height="${d}" viewBox="0 0 24 24" fill="${fill?'currentColor':'none'}" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${icons[k]}"/></svg>`;
}
const logo='<svg width="31" height="31" viewBox="20 22 68 65" aria-hidden="true"><path fill="#CDC1FF" d="M27 58 46 39 56 49 69 36H59V28H82V51H74V42L56 60 46 50 27 69Z"/><path fill="white" d="M33 77 46 64 56 74 76 54V66L61 81H51L46 76 41 81H33Z"/></svg>';
const wave='<div class="horizon" aria-hidden="true"></div>';
let tab='home',marketTab='up',watchTab='stars',diaryTab='复盘',active='',query='',returnSearch=false;
const studio=makeStudio({get,put,esc:escape,icon,toast,sheet,close,render,fetchJSON,apply(){
  tab='home';active='';window.scrollTo(0,0);render();
  if(!state().ok)scan();
}});
let stars=get('stars',[]),hold=get('hold',{}),entries=get('entries',[]),auto=get('auto',true);
let dir=get('directory',{}),names={...dir.stocks,...baseIndex,...funds},rows=[],quotes={},extras={},sources={},bars={},reports={};
let busy=false,failure='',received=0,lastTry=0,lastSmall=0,smallBusy=false,modal='',lastY=0,toastJob;
const total=()=>Object.keys(dir.stocks||{}).length;
const board=id=>id.startsWith('sh68')?'科创板':id.startsWith('sz30')?'创业板':id.startsWith('sh')?'沪市':'深市';
const glossary={
  balanced:'综合优选侧重波动较小、成交活跃且涨跌幅适中的股票。成交额大不能说明后面会涨。',
  trend:'日内强势关注开盘后走强、接近当日高点的股票。涨得快也可能回落得快。',
  value:'市盈率比较股价和每股收益，市净率比较股价和每股净资产。数值低也可能与盈利前景或资产质量有关。'
};
const lookup=id=>extras[id]||quotes[id]||{};
const label=id=>escape(lookup(id).name||names[id]||id.slice(2));
const price=(id,v)=>fmt(v,funds[id]?3:2);
const listButton=(a,t,c='primary')=>`<button class="${c}" data-do="${a}">${t}</button>`;
const tool=(a,k,t,style='')=>`<button class="tool ${style}" data-do="${a}" aria-label="${t}">${icon(k)}</button>`;
const star=id=>`<button class="star ${stars.includes(id)?'saved':''}" data-do="star:${id}" aria-label="${stars.includes(id)?'移出自选':'加入自选'}">${icon('watch',21,stars.includes(id))}</button>`;
function toast(msg){$('#toast').textContent=msg;$('#toast').className='show';clearTimeout(toastJob);toastJob=setTimeout(()=>$('#toast').className='',2100)}
function personal(k,value){if(put(k,value))return true;toast('本机空间不足，保存失败');return false}
function validDir(d){
  const ids=Object.keys(d?.stocks||{});
  return ids.length>=4800 && ids.length<=7000 && ids.every(id=>Engine.isStock(id)&&id!=='sh689009')&&/^\d{4}-\d\d-\d\d$/.test(d.date);
}
function acceptDir(d){
  dir=d;names={...d.stocks,...baseIndex,...funds};
  put('directory',d);
}
async function syncDirectory(){
  const date=cnDate();
  if(!validDir(dir)){
    const pack=await fetchJSON('/universe.json');
    if(validDir(pack))acceptDir(pack);
  }
  if(dir.date!==date){
    const remote=await fetchJSON('/directory');
    if(validDir(remote)&&remote.date<=date&&(!dir.date||remote.date>=dir.date)&&Object.keys(remote.stocks).length>total()*.98){
      acceptDir(remote);
    }
  }
  if(!validDir(dir))throw Error('名单不可用');
}
function state(){
  const s=Engine.status(rows);
  const trading=['live','closed','break'].includes(s.state);
  let issue=failure;
  if(!issue&&rows.length){
    if(!trading)issue='行情时间已过期，请检查网络和手机时间。';
    else if(dir.date.replace(/-/g,'')<s.time.slice(0,8))issue='交易所名单尚未更新，暂时不排名。';
    else if(received!==total()||s.count<total()*.95)issue='有效行情不足，等待下一次完整扫描。';
  }
  return {...s,issue,ok:!!rows.length&&!issue&&trading};
}
async function scan(){
  if(busy)return;
  busy=true;lastTry=Date.now();failure='';
  if(!rows.length)render();else spin();
  try{
    await syncDirectory();
    const ids=Object.keys(dir.stocks);
    if(!rows.length)render();
    const data=await fetchJSON('/scan?ids='+ids.join(','));
    received=data.received||0;
    if(data.total!==ids.length||received!==ids.length||!data.quotes?.length){
      failure=received?`已收到 ${received} / ${ids.length} 只响应，名单不完整。`:'未能获取全市场行情，请检查网络后重试。';
      rows=[];quotes={};
    }else{
      rows=data.quotes;
      quotes=Object.fromEntries(rows.map(q=>[q.id,q]));
      const snapshot=state();
      if(snapshot.ok&&snapshot.state==='closed'){
        const t=snapshot.time;
        Series.saveClose(rows,t.slice(0,4)+'-'+t.slice(4,6)+'-'+t.slice(6,8));
      }
      for(const q of rows){if(extras[q.id]&&q.time>=extras[q.id].time)delete extras[q.id];names[q.id]=q.name}
    }
  }catch(e){failure='暂时无法同步沪深名单或行情，请检查网络。';rows=[];quotes={}}
  finally{busy=false;render();if(modal==='rules')showRules()}
}
async function small(ids){
  ids=[...new Set(ids)].filter(id=>/^(sh|sz)\d{6}$/.test(id));
  for(let i=0;i<ids.length;i+=150){
    const part=ids.slice(i,i+150);
    try{
      const data=await fetchJSON('/quotes?ids='+part.join(','));
      for(const id of part)delete extras[id];
      for(const q of data.quotes||[]){
        if(!quotes[q.id]||q.time>=quotes[q.id].time)extras[q.id]=q;
        sources[q.id]=data.source;
      }
    }catch{for(const id of part)delete extras[id]}
  }
}
async function updateMini(){
  if(smallBusy)return;
  smallBusy=true;lastSmall=Date.now();spin();
  const ids=active?[active]:tab==='watch'?[...stars,...Object.keys(hold)]:[...Object.keys(baseIndex),...Object.keys(funds)];
  try{await small(ids)}finally{smallBusy=false;render()}
}
function spin(){document.querySelectorAll('[data-do="refresh"]').forEach(x=>x.classList.toggle('spin',active||tab==='watch'?smallBusy:busy))}
function refresh(){
  if(!active&&(tab==='home'||tab==='market'))scan();
  updateMini();
  if(active)loadInfo(active,true,false);
}
function infoBar(s){
  const current=s.ok&&s.state==='live';
  return `<div class="stamp"><span class="dot ${current?'live':''}"></span>${s.issue?'暂停排名':busy&&!rows.length?'扫描中':s.label}<span class="time">${s.time?stamp(s.time):''}</span></div>`;
}
function top(title,lead=logo,extra=''){
  return `<div class="top">${lead}<b>${title}</b><div class="push"></div>${extra}${tool('search','search','搜索股票')}${tool('refresh','refresh','刷新行情')}</div>`;
}
function indices(){
  return `<div class="indices">${Object.entries(baseIndex).map(([id,name])=>{
    const q=lookup(id);
    return `<button data-do="detail:${id}"><span>${name}${icon('next',12)}</span><b>${fmt(q.price)}</b><strong class="${cls(q.pct)}">${pct(q.pct)}</strong></button>`;
  }).join('')}</div>`;
}
function empty(title,msg,action=''){
  return `<div class="empty"><div class="emptyIcon">${icon('pulse',28)}</div><b>${title}</b><p>${msg}</p>${action}</div>`;
}
function rankCard(p,i){
  const q=quotes[p.id],id=q.id;
  return `<article class="pick card">
    <div class="spread">
    <button class="stock" data-do="detail:${id}"><span class="rank r${i+1}">${String(i+1).padStart(2,'0')}</span><span class="name">${escape(q.name)}<small>${id.slice(2)}<em>${board(id)}</em></small></span>
    <span class="spark" data-id="${id}" aria-label="近20日走势"></span>
    <span class="right quote ${cls(q.pct)}">${fmt(q.price)}<small>${pct(q.pct)}</small></span></button>${star(id)}</div>
    <button class="explain" data-do="detail:${id}">
    <span class="score">${icon('pulse',15)}${fmt(p.score,1)} 分</span>${p.reasons.slice(0,2).map(x=>`<span>${escape(x)}</span>`).join('')}</button>
    <button class="risk" data-do="detail:${id}">${icon('risk',14)}<span>${escape(p.risk)}</span>${icon('next',15)}</button>
  </article>`;
}
const foot='<div class="foot">仅供研究参考，匹配分不代表上涨概率。<br>行情可能延迟，投资有亏损风险。</div>';
function home(){
  const s=state();studio.update(rows,s);const picks=studio.list(rows,s);
  const recap=s.state==='closed'||s.state==='break';
  const section=s.issue?empty('本轮暂停排名',s.issue,listButton('refresh','重新扫描')):!s.ok?
    `<div class="loading"><i></i><b>正在扫描沪深 A 股</b><p>${total()?'核对 '+total()+' 只股票的报价和时间':'同步交易所股票名单'}</p></div>`:
    studio.error()?empty('策略暂未出榜',escape(studio.error()),listButton('retryStrategy','重试')):
    studio.progress()?'<div class="loading"><i></i><b id="strategy-progress">'+escape(studio.progress())+'</b><p>请保持页面打开，等待全量计算。</p></div>':
    picks.length?picks.map(rankCard).join(''):empty('暂无符合条件的股票','试试其他策略，或稍后再看。');
  return `<header class="hero">${top('投研台',logo,'<a class="checkUpdate" href="/check-update">检查更新</a>')}${infoBar(s)}
    <h1>${recap?'选股回顾':'今日荐股'} <span class="topten">Top 10</span></h1>
    <div class="summary">${s.ok?'沪深 A 股 · 已扫描 '+received.toLocaleString('en-US')+' 只':'沪深 A 股 · 全市场'}</div>
    ${wave}${indices()}</header>
  <section class="body mainlist">
    ${studio.quick()}
    <div class="meta"><button data-do="rules">${icon('timer',14)}${escape(studio.meta())}</button><button class="subtle" data-do="rules">${icon('info',14)}选股规则</button></div>
    ${s.ok?studio.summary():''}
    ${section}${foot}
  </section>`;
}
function table(ids,showHold=false){
  return `<div class="card table">${ids.map(id=>{
    const q=lookup(id),h=hold[id];
    return `<div class="row"><button class="stock" data-do="detail:${id}"><span class="name">${label(id)}<small>${id.slice(2)}　${q.time?stamp(q.time).slice(0,11):'暂无报价'}</small></span>
    <span class="right quote">${price(id,q.price)}${showHold?`<small>${h.qty} 股</small>`:''}</span><span class="change ${cls(q.pct)}">${pct(q.pct)}</span></button>
    ${showHold?tool('hold:'+id,'edit','编辑持仓'):star(id)}</div>${showHold?`<button class="holding" data-do="hold:${id}">成本 ${fmt(h.cost,3)} 元　浮盈亏 <b class="${cls(q.price-h.cost)}">${cash((q.price-h.cost)*h.qty)}</b></button>`:''}`;
  }).join('')}</div>`;
}
function choices(k,items,selected){return `<div class="tabs">${Object.entries(items).map(([id,t])=>listButton(k+':'+id,t,selected===id?'active':'')).join('')}</div>`}
function market(){
  const s=state();
  const rise=rows.filter(q=>q.pct>0).length,fall=rows.filter(q=>q.pct<0).length,even=rows.length-rise-fall;
  let data;
  if(marketTab==='etf')data=table(Object.keys(funds));
  else if(s.ok){
    const sorted=rows.slice().sort((a,b)=>marketTab==='up'?b.pct-a.pct:marketTab==='down'?a.pct-b.pct:b.amount-a.amount);
    data=table(sorted.slice(0,30).map(q=>q.id));
  }else data=empty(s.issue?'行情待更新':'正在获取行情',s.issue||'等待全市场扫描完成',listButton('refresh','刷新'));
  return `<header class="hero compact">${top('市场行情','')}${infoBar(s)}${wave}${indices()}</header>
  <section class="body"><h1>沪深涨跌分布</h1>${s.ok?`<div class="breadth card"><div class="spread"><b class="pos">涨 ${rise}</b><span>平 ${even}</span><b class="neg">跌 ${fall}</b></div><div class="bar"><i style="flex:${rise}"></i><i style="flex:${even}"></i><i style="flex:${fall}"></i></div><small>含有成交报价的 ${rows.length} 只股票</small></div>`:'<p>暂无完整分布</p>'}
  ${choices('market',{up:'涨幅',down:'跌幅',amount:'成交额',etf:'ETF'},marketTab)}
  <p class="caption">${marketTab==='etf'?'常用 ETF · 10 只':'行情排序 · 前 30 只，仅展示市场数据'}</p>${data}${foot}</section>`;
}
function watch(){
  const isHold=watchTab==='hold',ids=isHold?Object.keys(hold):stars;
  let summary='';
  if(isHold&&ids.length){
    const value=ids.reduce((sum,id)=>sum+lookup(id).price*hold[id].qty,0),cost=ids.reduce((sum,id)=>sum+hold[id].cost*hold[id].qty,0);
    summary=`<div class="card portfolio"><p>记录市值（元）</p><b>${fmt(value)}</b><p>浮动盈亏　<strong class="${cls(value-cost)}">${fmt(value-cost)}</strong>　不含费用</p></div>`;
  }
  return `<header>${top('我的自选','')}</header><section class="body">${choices('watch',{stars:'自选股',hold:'持仓记录'},watchTab)}${summary}
  <div class="heading"><h2>${isHold?'持仓':'自选'} · ${ids.length}</h2>${listButton('search',icon('plus',16)+'搜索添加','subtle')}</div>
  ${ids.length?table(ids,isHold):empty(isHold?'还没有持仓记录':'先关注一只股票',isHold?'进入个股详情，点「记持仓」手动填写。':'点股票旁边的星形图标即可加入自选。',listButton('search','搜索股票'))}
  <div class="foot">记录保存在这台手机上，未连接证券账户。<br>价格以各行标注的报价时间为准。</div></section>`;
}
function diary(){
  const list=entries.filter(x=>x.kind===diaryTab);
  return `<header><div class="top"><b>计划与复盘</b><div class="push"></div>${tool('rules','info','使用说明')}${tool('note','plus','新建记录')}</div></header><section class="body">
    ${choices('diary',{'复盘':'复盘笔记','计划':'观察计划'},diaryTab)}
    <div class="heading"><h2>${diaryTab} · ${list.length}</h2>${listButton('note',icon('edit',16)+'写'+diaryTab,'subtle')}</div>
    ${list.length?list.map(x=>`<article class="card note"><button data-do="note:${x.key}"><div class="spread"><b>${escape(x.title)}</b>${icon('edit',17)}</div><small>${x.date}</small><p>${escape(x.body)}</p></button></article>`).join(''):empty('写下第一篇'+diaryTab,diaryTab==='复盘'?'记录当时的判断和结果，下次回看更清楚。':'写下关注条件和需要重新判断的风险。',listButton('note','开始记录'))}
    <div class="foot">仅保存在本机。卸载应用会清空记录。</div></section>`;
}
let unmount,loadingDetail=false;
function finTable(id){
  const data=reports[id];
  if(!data)return '<p>正在获取财报…</p>';
  if(!data.reports?.length)return '<p>暂未获取到财报，请稍后刷新。</p>';
  return `<div class="fin"><div><span>报告期</span><span>营收</span><span>归母净利</span><span>净利同比</span></div>${data.reports.map(r=>`<div><span>${escape(String(r.REPORTDATE).slice(0,10))}</span><span>${cash(r.TOTAL_OPERATE_INCOME)}</span><span>${cash(r.PARENT_NETPROFIT)}</span><span class="${cls(r.SJLTZ)}">${pct(r.SJLTZ)}</span></div>`).join('')}</div>
    <p class="caption">东方财富 · 年初至报告期末累计值。同比是与上年同期相比的变化。</p>`;
}
function detail(id){
  const q=lookup(id),stock=Engine.isStock(id);
  const pairs=[['今开',price(id,q.open)],['最高',price(id,q.high)],['最低',price(id,q.low)],['昨收',price(id,q.prev)],['成交额',cash(q.amount)],['换手率',Number.isFinite(q.turnover)?fmt(q.turnover)+'%':'—']];
  if(stock)pairs.push(['市盈率',fmt(q.pe)],['市净率',fmt(q.pb)],['总市值',q.cap?fmt(q.cap)+'亿':'—']);
  const p=studio.list(rows,state()).find(p=>p.id===id);
  const hist=bars[id];
  return `<header><div class="top">${tool('back','back','返回')}<b>${label(id)}</b><span>${id.slice(2)}</span><div class="push"></div>${star(id)}${tool('refresh','refresh','更新个股')}</div></header>
    <section class="body details">
    <div class="card pad"><div class="bigprice ${cls(q.pct)}">${price(id,q.price)} <strong>${pct(q.pct)}</strong></div>
    <div class="caption">${q.time?escape(sources[id]||'腾讯行情')+' · '+stamp(q.time)+' 北京时间':loadingDetail?'正在更新…':'暂无最新报价'}</div>
    <div class="pairs">${pairs.map(([a,b])=>`<div><small>${a}</small>${b}</div>`).join('')}</div></div>
    ${p?`<div class="card pad match"><div class="spread"><b>${studio.title()} · ${fmt(p.score,1)} 分</b>${listButton('rules','查看规则','subtle')}</div> ${studio.match(p)}<p>${glossary[studio.classic()]||''}</p><p>${p.reasons.map(escape).join(' · ')}</p><span class="warn">${escape(p.risk)}</span><p class="caption">入榜快照 ${stamp(quotes[id].time)}，现价可能已变动。</p></div>`:''}
    <div class="card pad"><h2>历史走势</h2><div id="chart">${!hist?'<p>正在获取日线…</p>':!hist.bars?.length?'<p>暂无日线，请稍后刷新。</p>':''}</div>
    ${hist?.bars?.length?`<small>${escape(hist.source)} · 截至 ${escape(hist.bars[hist.bars.length-1][0])} · ${baseIndex[id]?'指数日线':'前复权日线'}</small>`:''}</div>
    ${stock?`<div class="card pad"><h2>财报摘要</h2>${finTable(id)}</div>`:''}
    <div class="foot">历史表现不能预测未来。报价可能有延迟。</div>
    </section><div class="actions">${listButton('note',icon('edit',18)+'写笔记','secondary')}${!baseIndex[id]?listButton('hold:'+id,hold[id]?'编辑持仓':'记持仓'):''}</div>`;
}
async function loadInfo(id,force=false,refreshQuote=true){
  loadingDetail=true;
  const jobs=refreshQuote?[small([id])]:[];
  if(force||!bars[id]||Date.now()-bars[id].saved>180000)
    jobs.push(fetchJSON('/history?id='+id).then(x=>{bars[id]={...x,saved:Date.now()}}).catch(()=>{bars[id]={}}));
  if(Engine.isStock(id)&&(force||!reports[id]))
    jobs.push(fetchJSON('/financial?id='+id).then(x=>{reports[id]=x}).catch(()=>{reports[id]={}}));
  await Promise.all(jobs);
  if(active===id){loadingDetail=false;render()}
}
// Thumbnails use actual adjusted daily bars. Limit background work to two requests at a time.
const pending=new Map();
let queue=[];
function paintSpark(id){
  const el=document.querySelector('.spark[data-id="'+id+'"]');
  const data=bars[id]?.bars?.slice(-20);
  if(!el||!data?.length)return;
  const q=quotes[id],last=data[data.length-1];
  if(q&&last[0].replace(/-/g,'')===q.time.slice(0,8)){
    data[data.length-1]=[last[0],last[1],q.price,last[3],last[4],last[5]];
  }
  el.innerHTML=Charts.spark(data,68,29);
}
function startThumbs(){
  while(queue.length&&pending.size<2&&!document.hidden&&!active&&tab==='home'){
    const id=queue.shift();
    if(pending.has(id))continue;
    const job=fetchJSON('/history?id='+id).then(data=>{
      if(data.bars?.length){bars[id]={...data,saved:Date.now()};paintSpark(id)}
    }).catch(()=>{}).finally(()=>{pending.delete(id);startThumbs()});
    pending.set(id,job);
  }
}
function thumbnails(){
  queue=[];
  document.querySelectorAll('.spark').forEach(el=>{
    const id=el.dataset.id;
    if(bars[id]?.bars?.length&&Date.now()-bars[id].saved<900000)paintSpark(id);
    else queue.push(id);
  });
  startThumbs();
}
function render(){
  let keep=active&&$('#chart')?.dataset.id===active?$('#chart'):null;
  if(!keep&&unmount){unmount();unmount=null}
  nav.hidden=!!active;
  nav.innerHTML=Object.entries(pages).map(([k,v])=>`<button class="${k===tab?'current':''}" data-do="tab:${k}">${icon(k,23)}${v}</button>`).join('');
  app.innerHTML=active?detail(active):({home,market,watch,diary}[tab])();
  if(!active&&tab==='home')thumbnails();
  if(active&&bars[active]?.bars?.length){
    const el=$('#chart');
    if(keep&&keep.dataset.saved===String(bars[active].saved))el.replaceWith(keep);
    else{
      if(unmount)unmount();
      el.dataset.id=active;el.dataset.saved=String(bars[active].saved);
      unmount=Charts.mount(el,bars[active].bars);
    }
  }
  spin();
}
function sheet(type,title,html){
  modal=type;
  document.body.classList.add('frozen');
  layer.innerHTML=`<div class="overlay" data-do="close"></div><section class="sheet ${type}" role="dialog" aria-label="${title}"><div class="sheetTop"><h2>${title}</h2>${tool('close','close','关闭')}</div>${html}</section>`;
}
function close(){
  modal='';layer.innerHTML='';document.body.classList.remove('frozen');
}
function showRules(){
  const s=state();
  const mode=studio.classic();
  const rules=mode?'<b>'+studio.title()+'</b><p>'+glossary[mode]+'</p><p>'+Engine.rules(mode)+'</p>':studio.rules();
  sheet('rules','选股规则与数据',`<div class="ruleBlock">${rules}
    <p>分数表示符合筛选条件的程度，不能当成上涨概率。列表中的小图按近 20 个交易日的走势着色，右侧百分比显示当日涨跌。</p>
    </div>
    <h3>本轮扫描</h3><p>交易所名单日期 ${escape(dir.date||'待获取')}，沪深 A 股 ${total()} 只，含主板、创业板和科创板。已响应 ${received} 只，时间和成交有效 ${s.count} 只。${s.time?'最新报价 '+stamp(s.time)+'（北京时间）。':''}</p>
    <p>交易时段只接受两分钟内的报价。要求名单全部响应，且至少 95% 有有效行情，停牌和缺字段的股票不评分。休市按最近收盘或午间快照回顾。全市场行情分批获取，各股时间可能不同。</p>
    <h3>新手怎么看</h3><p>红色表示上涨，绿色表示下跌。振幅表示当日最高价和最低价的差距相对昨收的大小。低估值可能源于业绩下滑，短期强势也可能反转。请结合财报和风险独立判断。</p>
    <button class="switch" data-do="auto">盘中每分钟自动更新<i class="${auto?'on':''}"></i></button>
    <p>全市场扫描耗流量，建议连 Wi-Fi 使用。仅在前台首页和行情页自动扫描全市场。关闭后可点右上角刷新。休市不持续轮询。</p>
    <h3>数据与隐私</h3><p>名单来自沪深交易所，全市场行情来自腾讯。日线来自腾讯、搜狐等，财务、公告和历史极值名单来自东方财富，使用公开接口，可能延迟或不可用。查询会向数据源发送证券代码。自选、持仓金额和笔记保存在本机，卸载后清除。</p>
    <p>投研台 Android · 仅供个人研究。规则未经收益回测，无法保证收益。</p>`);
}
function results(){
  const term=query.trim().toUpperCase();
  const ids=term?Object.keys(names).filter(id=>id.toUpperCase().includes(term)||String(names[id]).toUpperCase().includes(term))
   .sort((a,b)=>Number(b.slice(2)===term)-Number(a.slice(2)===term)).slice(0,40):[...new Set([...stars,...Object.keys(baseIndex),...Object.keys(funds)])].slice(0,20);
  $('#hits').innerHTML=`<p class="caption">${term?'匹配结果 · 最多显示 40 条':'自选与常用指数、ETF'}</p>`+(ids.length?table(ids):'<p>没有找到，请输入沪深股票名称或六位代码。</p>');
}
function search(){
  sheet('search','搜索股票',`<div class="input">${icon('search')}<input placeholder="股票简称或六位代码" maxlength="20" id="query" value="${escape(query)}" autocomplete="off" type="search"></div><div id="hits"></div>`);
  results();$('#query').oninput=e=>{query=e.target.value;results()};$('#query').focus();
}
function editHold(id){
  const h=hold[id];
  sheet('holdingEdit',label(id)+' · 持仓记录',`
    <label>持有数量（股或份）<input id="qty" inputmode="numeric" type="number" placeholder="填写数量" value="${h?.qty||''}"></label>
    <label>每股或每份成本（元）<input id="cost" inputmode="decimal" type="number" step="any" placeholder="填写成本价" value="${h?.cost||''}"></label>
    <p>仅记录在本机，不会产生交易。</p>
    <div class="spread">${h?listButton('removeHold:'+id,'删除记录','danger'):''}${listButton('saveHold:'+id,'保存持仓')}</div>`);
}
function note(key){
  const x=entries.find(x=>String(x.key)===key);
  sheet('noteEdit',x?'编辑记录':'新建记录',`
  <label>记录类型<select id="kind">${['复盘','计划'].map(k=>`<option ${k===(x?.kind||diaryTab)?'selected':''}>${k}</option>`).join('')}</select></label>
  <label>标题<input id="title" maxlength="50" placeholder="例如，今天关注的公司" value="${x?escape(x.title):active?label(active):''}"></label>
  <label>内容<textarea id="memo" maxlength="4000" rows="6" placeholder="写下观察、判断依据和风险…">${escape(x?.body||'')}</textarea></label>
  <div class="spread">${x?listButton('removeNote:'+key,'删除记录','danger'):''}${listButton('saveNote:'+(key||''),'保存记录')}</div>`);
}
function confirmRemoval(act){
  sheet('remove','确认删除这条记录？',`<p>删除后无法恢复。</p><div class="spread">${listButton('close','取消','secondary')}${listButton(act,'确认删除','danger')}</div>`);
}
function goBack(){
  if(modal){close();return true}
  if(active){active='';render();window.scrollTo(0,lastY);if(returnSearch)search();returnSearch=false;return true}
  if(tab!=='home'){tab='home';render();window.scrollTo(0,0);resume();return true}
  return false;
}
function action(act){
  const [k,a]=act.split(':');
  switch(k){
    case 'st':studio.action(act);break;
    case 'tab': if(a==='settings'){studio.action('st:library');break} tab=a;render();window.scrollTo(0,0);if(a==='watch')updateMini();else resume();break;
    case 'market':marketTab=a;render();break;
    case 'watch':watchTab=a;render();break;
    case 'diary':diaryTab=a;render();break;

    case 'refresh':refresh();break;
    case 'retryStrategy':if(state().ok){studio.update(rows,state(),true);render()}else refresh();break;
    case 'auto':auto=!auto;put('auto',auto);render();showRules();if(auto)resume();break;
    case 'rules':showRules();break;
    case 'search':query='';search();break;
    case 'detail':returnSearch=modal==='search';close();lastY=window.scrollY;active=a;loadingDetail=true;render();window.scrollTo(0,0);loadInfo(a);break;
    case 'back':goBack();resume();break;
    case 'close':close();break;
    case 'star':{
      const on=stars.includes(a),next=on?stars.filter(id=>id!==a):[a,...stars];
      if(!personal('stars',next))break;
      stars=next;render();if(modal==='search')results();toast(on?'已移出自选':'已加入自选');break;
    }
    case 'hold':editHold(a);break;
    case 'saveHold':{
      const qty=Number($('#qty').value),cost=Number($('#cost').value);
      if(!Number.isInteger(qty)||qty<=0||qty>1e10||!(cost>0&&cost<1e7)){toast('请检查数量和成本，数量应为正整数');break}
      const data={...hold,[a]:{qty,cost}};
      if(!personal('hold',data))break;
      hold=data;close();watchTab='hold';render();toast('已保存到自选页的持仓记录');break;
    }
    case 'removeHold':confirmRemoval('dropHold:'+a);break;
    case 'dropHold':{
      const next={...hold};delete next[a];if(!personal('hold',next))break;
      hold=next;close();render();toast('持仓记录已删除');break;
    }
    case 'note':note(a);break;
    case 'saveNote':{
      const kind=$('#kind').value,title=$('#title').value.trim(),body=$('#memo').value.trim();
      if(!title||!body){toast('请填写标题和内容');break}
      const old=entries.find(x=>String(x.key)===a);
      const next=[{kind,title,body,key:old?.key||Date.now(),date:old?.date||cnDate()},...entries.filter(x=>x!==old)];
      if(!personal('entries',next))break;
      entries=next;diaryTab=kind;close();render();toast('已保存到复盘页');break;
    }
    case 'removeNote':confirmRemoval('dropNote:'+a);break;
    case 'dropNote':{
      const next=entries.filter(x=>String(x.key)!==a);
      if(!personal('entries',next))break;
      entries=next;close();render();toast('记录已删除');break;
    }
  }
}
document.addEventListener('click',ev=>{
  const el=ev.target.closest('[data-do]');if(el)action(el.dataset.do);
});
function resume(){
  if(document.hidden||tab==='diary'&&!active)return;
  const now=Date.now(),live=Engine.isTrading(now);
  if(!active&&tab!=='watch'){
    if(!busy&&(tab==='home'||tab==='market')){
      const s=state();
      if((auto&&now-lastTry>=(live?60000:900000))||(!lastTry))scan();
      else if(!s.ok||s.state!=='live')render();
    }
  }
  if(auto&&now-lastSmall>=(live?60000:900000))updateMini();
}
window.onDeviceBack=()=>{const back=goBack();resume();return back};
window.resumeDesk=resume;
document.addEventListener('visibilitychange',resume);
let lastTrading=Engine.isTrading();
setInterval(()=>{
  if(document.hidden)return;
  const live=Engine.isTrading();
  if(live!==lastTrading){
    lastTrading=live;render();if(auto)refresh();
  }else if(live){
    if(!studio.progress())resume();
    if(!active&&(tab==='home'||tab==='market')&&rows.length&&Date.now()-lastTry>=90000){
      if($('.pick')||$('.breadth'))render();
    }
  }else if(!busy&&!active&&tab==='home'&&rows.length&&$('.pick')&&!state().ok)render();
},5000);
render();refresh();
})();
