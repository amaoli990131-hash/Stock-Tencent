'use strict';
window.makeStudio = function({get,put,esc,icon,toast,sheet,close,apply,render,fetchJSON}) {
  const {presets,groups,dims,fields}=Strategy;
  const catalog=groups.flatMap((group,i)=>group.items.map(x=>({...x,group:i})));
  const rule=Object.fromEntries(catalog.map(x=>[x.key,x]));
  const isExtreme=k=>k.endsWith('_in_hist');
  const isNews=k=>rule[k].group===6||['investor_investigation','increase_holding'].includes(k);
  const isTech=k=>rule[k].group>=3&&!isNews(k)&&!isExtreme(k);
  const blank=()=>({filters:{},weights:{value:25,quality:25,growth:25,cashflow:25},board:'all',excludeST:true,keys:[],op:'AND'});
  const copy=v=>JSON.parse(JSON.stringify(v));
  const preset=id=>({...blank(),...copy(presets.find(p=>p.id===id))});
  const day=t=>t.slice(0,4)+'-'+t.slice(4,6)+'-'+t.slice(6,8);
  const today=()=>new Date(Date.now()+8*3600000).toISOString().slice(0,10);
  const boards={all:'沪深 A 股',main:'主板',growth:'创业板',star:'科创板'};
  const tabs=['预设','策略库','条件与权重','我的'];
  const classic={balanced:'综合优选',trend:'日内强势',value:'低估值'};
  const modeTitle=d=>d.name||classic[d.classic]||(d.keys.length>1?(d.op==='AND'?'全部命中':'任一命中')+' · '+d.keys.length+' 项':d.keys.length?rule[d.keys[0]].name:'自定义筛选');
  let config=get('screen-v2',null)||preset('quality_growth'), saved=get('savedScreens',[]);
  let draft,section=1,group=0,multi=false,query='',pendingDelete=-1;
  let guideKey='',guideQuery='',guideGroup='',guideY=0,fromIndex=false;
  let job=0, message='',error='',results=null,previous=null;
  const snapshots={},inflight={};
  if (config.keys?.some(isTech)) Series.warm();
  const load=async (type,force=false)=>{
    if(inflight[type])return inflight[type];
    const task=(async()=>{
      let pack=snapshots[type]||get('pack:'+type,null);
      if(!pack)pack=await fetchJSON('/'+type+'.json').catch(()=>null);
      const date=type==='extreme'?'date':'fetched';
      if(force||!pack||pack[date]!==today()){
        const data=await fetchJSON('/'+type).catch(()=>null);
        if(data?.[date]&&(!pack||data[date]>=pack[date])&&(type!=='factors'||Object.keys(data.data||{}).length>=4800)){
          pack=data;put('pack:'+type,pack);
        }
      }
      if(pack)snapshots[type]=pack;
      return pack;
    })();
    inflight[type]=task;
    try{return await task}finally{delete inflight[type]}
  };
  function update(rows,s,force=false){
    if(!s.ok||config.classic)return;
    if(previous===rows&&!force)return;
    previous=rows;
    const ticket=++job, d=config, date=day(s.time), started=performance.now();
    const tech=d.keys.some(isTech), news=d.keys.filter(isNews),ex=d.keys.some(isExtreme);
    message=tech?'正在载入全市场日线…':'正在核对财报与行情…';
    error='';results=null;
    const progress=text=>{
      if(job!==ticket)return;
      message=text;
      const el=document.getElementById('strategy-progress');
      if(el)el.textContent=text;
    };
    (async()=>{
      try {
        const [f,e,x,snapshot]=await Promise.all([load('factors'),news.length?load('events',force):null,
          ex?load('extreme',force):null,tech?Series.forScreen(rows.map(q=>q.id),date,progress):null]);
        if(job!==ticket)return;
        if(!f?.data||!f.date||f.date>date)throw Error('尚未取得适用的财报，无法进行四维排名。');
        if(today()!==f.fetched&&Date.parse(today())-Date.parse(f.fetched)>7*86400000)
          throw Error('财务快照已超过 7 天未更新，请联网刷新。');
        if(ex&&(!x||x.date!==date))throw Error('东财历史极值名单未更新到 '+date+'，稍后再试。');
        for(const k of news){
          if(!e?.dates?.[k]||!e?.rules?.[k]||e.errors?.[k]||Date.parse(date)-Date.parse(e.dates[k])>7*86400000)
            throw Error(rule[k].name+' 的事件数据缺失或已过期，请稍后重试。');
        }
        const input=Engine.eligible(rows);
        if(input.length<rows.length*.95)throw Error('部分报价已过期，请刷新行情。');
        progress('正在计算四维分数和全量命中…');
        const history=tech?snapshot(input,d.keys.filter(isTech).every(k=>k.includes('macd'))):null;
        if(tech&&Object.keys(history).length<input.length*.99)throw Error('技术指标的价量覆盖不足，请刷新行情。');
        const data=Strategy.run(input,d,f,e,history,x);
        results={...data,date,finDate:f.date,fetched:f.fetched,missing:tech?input.length-Object.keys(history).length:0,news:news.map(k=>rule[k].name+' '+e.dates[k]),
          seconds:((performance.now()-started)/1000).toFixed(2)};
        message='';
      }catch(err){
        if(job===ticket){error=err.message||'数据暂不可用，请重试。';message=''}
      }
      if(job===ticket)render();
    })();
  }
  function select(d){
    config=copy(d);put('screen-v2',config);job++;previous=null;results=null;error='';message='';
    close();apply();
  }
  function list(rows,s){
    if(!s.ok)return [];
    if(config.classic)return Engine.rank(rows,config.classic);
    if(!results||previous!==rows)return [];
    const ids=new Set(Engine.eligible(rows).map(q=>q.id));
    return results.picks.filter(p=>ids.has(p.id));
  }
  function quick(){
    return `<div class="selector"><button data-do="st:open" class="choose">${icon('settings',17)}<b>${esc(modeTitle(config))}</b>${icon('next',15)}</button>
      <button data-do="st:library" class="allRules">${icon('list',15)} 策略库 · 98</button></div>
      <div class="fast">${presets.map(p=>`<button class="${p.id===config.id?'selected':''}" data-do="st:quick:${p.id}">${p.name}</button>`).join('')}</div>`;
  }
  function meta(){
    if(config.classic)return '近 20 日走势';
    if(!results)return '沪深全市场';
    return '命中 '+results.count+' 只 · 财报 '+results.finDate;
  }
  function names(keys){return keys.map(k=>esc(rule[k].name)).join('、')}
  function summary(){
    if(!results||!config.keys.length)return '';
    const parts=config.keys.map(k=>rule[k].name+' '+results.counts[k]+' 只');
    return `<div class="summaryKeys">${esc(parts.join(config.op==='AND'?' ∩ ':' ∪ '))} · 筛选用时 ${results.seconds} 秒${results.news.length?'<br>事件日 · '+esc(results.news.join('，')):''}${results.missing?'<br>'+results.missing+' 只股票缺少日线或价量，未计算技术信号。':''}</div>`;
  }
  function rules(){
    if(config.classic)return '';
    const filters=fields.filter(f=>config.filters[f.key]);
    return `<b>${esc(modeTitle(config))} · ${boards[config.board]}</b>
      <p>${config.excludeST?'剔除 ST 与退市标记。':'包含风险标记股。'}${config.keys.length>1?config.op==='AND'?'所有所选策略均需命中。':'任一所选策略命中即可。':''}</p>
      ${config.keys.map(k=>`<p><strong>${esc(rule[k].name)}</strong><br>${esc(describe(k))}</p>`).join('')}
      ${filters.map(f=>{const [a,b]=config.filters[f.key];return `<div>${f.label} ${a??'不限'} 至 ${b??'不限'} ${f.unit}</div>`}).join('')}
      <p>${dims.map(d=>d.label+' '+config.weights[d.key]).join(' · ')}</p>
      <p>各指标按有效沪深报价计算百分位。估值和市现率越低越好，非正值记零。其他指标取高值。缺失不填零，设了区间的指标缺失时不入选。按可用维度的权重加权，先合并全量命中，再取前 10 名。</p>
      <p>财报期 ${results?.finDate||'待更新'}，财务快照 ${results?.fetched||'待更新'}。股息率按最近一期已实施的每股分红和现价估算。指标和大师风格使用本地公式，可能与电脑版不同。</p>`;
  }
  function match(p){
    if(!p.dims)return '';
    const number=(v,n=1)=>Number.isFinite(v)?v.toFixed(n):'—';
    return `<div class="scoregrid">${dims.map(d=>`<div><small>${d.label}</small><strong>${number(p.dims[d.key])}</strong><i><s style="width:${p.dims[d.key]||0}%"></s></i></div>`).join('')}</div>
    ${p.hits.length?`<p>命中 ${names(p.hits)}</p>`:''}
    <details class="metricTable"><summary>查看 14 项指标 · 财报 ${results?.finDate||'—'}</summary>${fields.map(f=>`<div class="spread"><small>${f.label}（${f.unit}）</small><strong>${number(p.metrics[f.key],f.digits)}</strong></div>`).join('')}</details>`;
  }
  function describe(k){
    if(isNews(k)&&!snapshots.events)return '事件数据 · 运行时核对日期和统计口径。';
    if(isExtreme(k)&&!snapshots.extreme)return '采用东方财富选股器的同日历史极值名单。';
    return Strategy.describe(k,snapshots.events,snapshots.extreme);
  }
  function open(at){
    if(at===1)Series.warm();
    section=at;draft=copy(config);
    if(draft.classic||at===1&&draft.id)draft=blank();
    multi=draft.keys.length>1;group=rule[draft.keys[0]]?.group||0;
    query='';pendingDelete=-1;
    sheet('studio','策略选股','<div id="builder"></div>');
    document.querySelector('.studio .sheetTop h2').insertAdjacentHTML('afterend',
      b('manual',icon('book',16)+'策略说明书',false,'manualLink'));
    build();
  }
  const b=(action,text,selected='',cl='')=>`<button class="${cl}${selected?' selected':''}" data-do="st:${action}">${text}</button>`;
  function shelf(){
    return `<h3>原版预设</h3><p class="caption">点选后可调整指标区间和四维权重。</p>
      <div class="presetGrid">${presets.map((p,i)=>b('pick:'+p.id,`<span>0${i+1}</span><strong>${p.name}</strong><small>${p.desc}</small>`,draft.id===p.id)).join('')}</div>
      <h3>手机版快捷策略</h3><div class="boardChoice">${Object.keys(classic).map(k=>b('classic:'+k,classic[k],draft.classic===k)).join('')}</div>`;
  }
  function picker(){
    return `<div class="how">${b('single','单策略',!multi)}${b('multiple','自由组合',multi)}
      ${multi?`<span>${draft.keys.length} / 6</span>`:''}</div>
      ${multi?`<div class="join">${b('op:AND','全部命中 · AND',draft.op==='AND')}${b('op:OR','任一命中 · OR',draft.op==='OR')}</div>`:''}
      <div class="findRule">${icon('search',17)}<input id="rulequery" type="search" value="${esc(query)}" placeholder="搜索 98 项策略，如金叉"></div>
      <div id="catalog">${catalogue()}</div>`;
  }
  function catalogue(){
    const needle=query.toLowerCase().trim();
    const choices=needle?catalog.filter(x=>x.name.toLowerCase().includes(needle)||groups[x.group].group.includes(needle)):groups[group].items;
    return `<div class="catalog ${needle?'filtered':''}">${needle?'':`<div class="groups">${groups.map((g,i)=>b('group:'+i,`<span>${g.group.replace('技术面-','')}</span><small>${g.items.length}</small>`,i===group)).join('')}</div>`}
      <div class="signals">${choices.map(x=>`<div class="signalRow">${b('key:'+x.key,`<span>${x.name}</span>${draft.keys.includes(x.key)?icon('check',16):icon('plus',14)}`,draft.keys.includes(x.key))}<button class="signalHelp" data-do="st:explain:${x.key}" aria-label="阅读${esc(x.name)}说明">${icon('book',17)}</button></div>`).join('')||'<p>没有匹配项</p>'}</div></div>
      <div id="focusRule">${focusRule()}</div>`;
  }
  function focusRule(){
    const last=draft.keys[draft.keys.length-1];
    return last?`<div class="focusRule"><b>${rule[last].name}</b><p>${esc(describe(last))}</p></div>`:'<p class="caption">点选策略查看判定条件。跨组选择请用「自由组合」。</p>';
  }
  // Reading never changes the current screen or an unfinished combination.
  function guideList(){
    const needle=guideQuery.trim().toLowerCase().replace(/\s/g,'');
    const items=catalog.filter(x=>{
      const g=StrategyGuide[x.key];
      return (guideGroup===''||String(x.group)===guideGroup)&&
        [x.name,groups[x.group].group,g.plain,g.rule].join(' ').toLowerCase().replace(/\s/g,'').includes(needle);
    });
    let last=-1;
    return (needle||guideGroup!==''?`<div class="guideCount">找到 ${items.length} 项策略</div>`:'')+
      (items.map(x=>{
        const label=last!==x.group?`<h3>${esc(groups[x.group].group)}</h3>`:'';
        last=x.group;
        return label+b('read:'+x.key,`<span><b>${esc(x.name)}</b><small>${esc(StrategyGuide[x.key].plain)}</small></span>${icon('next',16)}`,false,'guideItem');
      }).join('')||'<p>没有匹配的策略。试试“股息”“均线”或“金叉”。</p>');
  }
  function showGuide(key=''){
    let book=document.querySelector('#strategyBook');
    if(!book){
      book=document.createElement('section');book.id='strategyBook';
      document.querySelector('.sheet.studio').append(book);
      document.querySelector('#builder').setAttribute('inert','');
      document.querySelector('.studio .sheetTop').setAttribute('inert','');
    }
    guideKey=key;
    const bar=`<div class="guideBar">${b('guideBack',icon('back',17)+(key&&fromIndex?'目录':'返回'))}<b>策略说明书</b><span>${catalog.length} 项</span></div>`;
    if(!key){
      book.innerHTML=bar+`<div class="guideSearch"><div class="findRule">${icon('search',17)}<input type="search" id="guideQuery" aria-label="搜索策略说明" placeholder="搜策略名或关键词" value="${esc(guideQuery)}"></div>
        <select id="guideGroup" aria-label="策略说明分类"><option value="">全部分类</option>${groups.map((g,i)=>`<option value="${i}" ${String(i)===guideGroup?'selected':''}>${esc(g.group.replace('技术面-',''))}</option>`).join('')}</select></div>
        <div class="guideBody" id="guideList">${guideList()}</div>`;
      const list=book.querySelector('#guideList');
      list.scrollTop=guideY;
      book.querySelector('input').oninput=e=>{guideQuery=e.target.value;list.innerHTML=guideList();list.scrollTop=0};
      book.querySelector('select').onchange=e=>{guideGroup=e.target.value;list.innerHTML=guideList();list.scrollTop=0};
      return;
    }
    const x=rule[key], g=StrategyGuide[key], picked=draft.keys.includes(key);
    const extra=(isNews(key)&&snapshots.events)||(isExtreme(key)&&snapshots.extreme);
    book.innerHTML=bar+`<div class="guideBody">
      <div class="guideLead"><small>${esc(groups[x.group].group)}</small><h2>${esc(x.name)}</h2><p>${esc(g.plain)}</p></div>
      <div class="guideNotes"><h3>${icon('settings',17)}怎样才算符合</h3><p>${esc(g.rule)}</p>
        ${extra?'<p>'+esc(describe(key))+'</p>':''}
        <h3>${icon('edit',17)}举个例子 <small>虚构数据</small></h3><p>${esc(g.example)}</p>
        <h3>${icon('risk',17)}容易误解的地方</h3><p>${esc(g.caution)}</p></div>
      <p class="guideTip">${isTech(key)?'日线按交易日计算。盘中用最新价暂代收盘价，收盘时信号可能变化。':''}命中这项策略只说明条件符合。板块、其他条件和排序也会影响最终名单。</p></div>
      <div class="guideActions">${b('contents',icon('list',16)+'全部策略')}${b('chooseGuide:'+key,picked?'已选中 · 返回策略库':multi?'加入组合':'选用此策略',false,'run')}</div>`;
  }
  function hideGuide(){
    document.querySelector('#strategyBook')?.remove();
    document.querySelector('#builder')?.removeAttribute('inert');
    document.querySelector('.studio .sheetTop')?.removeAttribute('inert');
  }
  function back(){
    if(!document.querySelector('#strategyBook'))return false;
    if(guideKey&&fromIndex)showGuide();else hideGuide();
    return true;
  }
  function controls(){
    return `<div class="spread"><h3>股票范围</h3>${b('reset','重置条件',false,'plain')}</div>
      <div class="boardChoice">${Object.keys(boards).map(k=>b('board:'+k,boards[k],draft.board===k)).join('')}</div>
      <label class="checkrow"><input id="omit" type="checkbox" ${draft.excludeST?'checked':''}>剔除 ST 和退市标记股票</label>
      <h3>综合评分权重</h3><div class="sliders">${dims.map(d=>`<label>${d.label}<input type="range" min="0" max="100" data-weight="${d.key}" value="${draft.weights[d.key]}"><output>${draft.weights[d.key]}</output></label>`).join('')}</div>
      <h3>区间筛选</h3><p class="caption">留空表示不限。填入下限或上限后，缺少这项数据的股票将被排除。</p>
      ${[...new Set(fields.map(f=>f.group))].map(g=>`<h4>${g}</h4>`+fields.filter(f=>f.group===g).map(f=>`<div class="rangeRow"><label>${f.label}<small>${f.unit}</small></label>${[0,1].map(n=>`<input type="number" step="any" data-field="${f.key}" data-bound="${n}" value="${draft.filters[f.key]?.[n]??''}" aria-label="${f.label}${n?'上限':'下限'}" placeholder="${n?'上限':'下限'}">`).join('')}</div>`).join('')).join('')}`;
  }
  function collection(){
    return `<h3>保存当前设置</h3><p>${esc(modeTitle(draft))} · ${boards[draft.board]}</p>
      <input id="saveName" maxlength="24" placeholder="给这套策略起个名字">
      ${b('save','保存到我的策略',false,'saveConfig')}
      <h3>已保存 · ${saved.length}</h3>${saved.map((d,i)=>`<div class="savedRow">${b('use:'+i,esc(d.name),false,'reuse')}${b('delete:'+i,pendingDelete===i?'确认删除':'删除',false,'remove')}</div>`).join('')||'<p>暂未保存策略。设置仅保存在本机。</p>'}`;
  }
  function footer(){
    const hints=draft.keys.map(k=>b('remove:'+k,esc(rule[k].name)+' ×')).join('');
    return `${hints?`<div class="chosen">${hints}</div>`:''}<div class="applyRow"><div><b>${esc(modeTitle(draft))}</b><small>${boards[draft.board]} · ${Object.keys(draft.filters).length} 项条件</small></div>${b('run','查看前 10 名 '+icon('next',16),false,'run')}</div>`;
  }
  function build(){
    const el=document.querySelector('#builder');if(!el)return;
    el.innerHTML=`<div class="buildTabs">${tabs.map((t,i)=>b('page:'+i,t,i===section)).join('')}</div>
      <div class="buildPanel">${[shelf,picker,controls,collection][section]()}</div>
      <div class="buildFooter">${footer()}</div>`;
    el.oninput=e=>{
      const input=e.target,{field,weight,bound}=input.dataset;
      if(input.id==='rulequery'){query=input.value;el.querySelector('#catalog').innerHTML=catalogue();return}
      if(input.id==='saveName')return;
      if(input.id==='omit')draft.excludeST=input.checked;
      if(field){
        const r=draft.filters[field]||[null,null];r[+bound]=input.value===''?null:Number(input.value);
        if(r.every(v=>v===null))delete draft.filters[field];else draft.filters[field]=r;
      }
      if(weight){draft.weights[weight]=+input.value;input.nextElementSibling.textContent=input.value}
      rename();el.querySelector('.buildFooter').innerHTML=footer();
    };
  }
  function rename(){delete draft.id;delete draft.name;delete draft.desc;delete draft.classic}
  function valid(){
    if(!Object.values(draft.weights).some(w=>w>0)){toast('至少保留一个大于零的权重');return false}
    for(const f of fields){
      const [lo,hi]=draft.filters[f.key]||[];
      if(lo!=null&&hi!=null&&lo>hi){toast(f.label+'下限不能超过上限');return false}
    }
    if(section===1&&!draft.keys.length){toast('请先选择一项策略');return false}
    return true;
  }
  function action(code){
    const [,cmd,a]=code.split(':');
    if(cmd==='manual'||cmd==='explain'){
      if(!document.querySelector('#builder'))open(1);
      guideQuery='';guideGroup='';guideY=0;fromIndex=false;
      showGuide(cmd==='explain'?a:'');return;
    }
    if(cmd==='read'){
      guideY=document.querySelector('#guideList').scrollTop;
      fromIndex=true;showGuide(a);return;
    }
    if(cmd==='guideBack'){back();return}
    if(cmd==='contents'){guideQuery='';guideGroup='';guideY=0;showGuide();return}
    if(cmd==='chooseGuide'){
      if(multi&&draft.keys.length>=6&&!draft.keys.includes(a)){toast('最多组合 6 项策略');return}
      if(section===2&&!valid())return;
      hideGuide();
      if(draft.id||draft.classic)draft=blank();
      section=1;group=rule[a].group;query='';
      if(!draft.keys.includes(a)){draft.keys=multi?[...draft.keys,a]:[a];rename()}
      build();
      document.querySelector('.groups .selected')?.scrollIntoView({block:'nearest'});
      document.querySelector('[data-do="st:key:'+a+'"]')?.scrollIntoView({block:'nearest'});
      return;
    }
    if(cmd==='quick'){select(preset(a));return}
    if(cmd==='open'||cmd==='library'){open(cmd==='library'?1:config.id||config.classic?0:config.keys.length?1:2);return}
    const panel=document.querySelector('.buildPanel');
    const old=panel?.scrollTop||0,gy=panel?.querySelector('.groups')?.scrollTop||0,sy=panel?.querySelector('.signals')?.scrollTop||0;
    switch(cmd){
      case 'page':
        if(section===2&&!valid())return;
        section=+a;query='';
        if((section===1||section===2)&&(draft.classic||section===1&&draft.id))draft=blank();
        break;
      case 'pick':draft=preset(a);multi=false;break;
      case 'classic':draft={...blank(),classic:a};break;
      case 'group':group=+a;query='';break;
      case 'multiple':multi=true;break;
      case 'single':multi=false;draft.keys=draft.keys.slice(0,1);rename();break;
      case 'op':draft.op=a;rename();break;
      case 'remove':case 'key':
        if(draft.keys.includes(a))draft.keys=draft.keys.filter(k=>k!==a);
        else if(multi&&draft.keys.length===6){toast('最多组合 6 项策略');return}
        else draft.keys=multi?[...draft.keys,a]:[a];
        rename();break;
      case 'board':draft.board=a;rename();break;
      case 'reset':draft={...blank(),keys:draft.keys,op:draft.op};break;
      case 'save':{
        if(!valid())return;
        const name=document.querySelector('#saveName').value.trim();
        if(!name){toast('请填写名称');return}
        if(saved.some(s=>s.name===name)){toast('已有同名策略，请换个名字');return}
        const next=[{...copy(draft),name},...saved];
        if(!put('savedScreens',next)){toast('保存失败，请检查存储空间');return}
        saved=next;draft=copy(saved[0]);pendingDelete=-1;toast('已保存');break;
      }
      case 'delete':
        if(pendingDelete===+a){saved.splice(+a,1);put('savedScreens',saved);pendingDelete=-1}
        else pendingDelete=+a;
        break;
      case 'use':select(saved[+a]);return;
      case 'run':if(valid())select(draft);return;
    }
    build();
    if(cmd!=='page')document.querySelector('.buildPanel').scrollTop=old;
    if(document.querySelector('.groups'))document.querySelector('.groups').scrollTop=gy;
    if(cmd!=='group'&&document.querySelector('.signals'))document.querySelector('.signals').scrollTop=sy;
  }
  return {update,action,quick,list,match,meta,rules,summary,back,factors:()=>load('factors'),
    title:()=>esc(modeTitle(config)),classic:()=>config.classic,progress:()=>message,error:()=>error,
    tags:p=>p.hits?.length?`<div class="hitTags">${esc(names(p.hits))}</div>`:''};
};
