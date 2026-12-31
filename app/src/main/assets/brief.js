/* Native code owns all archives, schedule and user-granted directory access.
 * Only the fixed local action routes below can navigate out of this view. */
'use strict';
function makeBrief({esc,icon,fmt,pct,cls,cnDate,fetchJSON,sheet,toast,render,visible}){
  const dateOK=d=>typeof d==='string'&&/^\d{4}-\d\d-\d\d$/.test(d);
  const count=n=>Number.isInteger(n)&&n>=0?n:'—';
  const picks=x=>x?.status==='published'&&Array.isArray(x.picks)?x.picks.filter(Boolean).slice(0,2):[];
  const status={empty:'今日无股票达标',insufficient:'数据不足',timeout:'筛选超时',missed:'错过本期'};
  const issueLabel=x=>picks(x).length?'入选 '+picks(x).length+' 只':
    x.status==='empty'&&x.date!==today()?'本期无股票达标':status[x.status]||'未能核实';
  const today=()=>data?.today||cnDate();
  const getIssue=date=>data?.issues.find(item=>item.date===date);
  // Refresh the native eligibility flag when crossing a Beijing clock boundary.
  const phase=ms=>{
    const at=new Date(ms+28800000).toISOString().slice(11,16);
    return at<'14:00'?'before':at<'14:10'?'regular':at<'15:00'?'live':'close';
  };
  const canSupplement=x=>today()===cnDate()&&(!x||x.date===today()&&['missed','timeout','insufficient'].includes(x.status))
    &&(data?.canSupplement||data?.supplementing)&&['live','close'].includes(phase(Date.now()));
  // Observations belong only to today's screen. Never use them as picks or in history.
  function previewFor(x){
    if(!data||today()!==cnDate()||x?.status==='published')return null;
    const s=data.supplementPreview;
    const report=canSupplement(x)&&s?.date===today()&&Array.isArray(s.preview)?s:x;
    if(!Array.isArray(report?.preview)||report.date!==today()||report.demo||report.mode==='demo')return null;
    const list=report.preview.filter(p=>Engine.isStock(p?.id)&&Number.isFinite(p.price)&&p.price>0&&
      Number.isFinite(p.baseScore)&&p.baseScore>=0&&p.baseScore<=90).slice(0,2);
    if(!list.length&&report.preview.length)return null;
    return {report,list,manual:report===s||!!report.supplement};
  }
  const oldScan=()=>/核对\s*\d+\s*只，\s*\d+\s*只有效报价|公告索引不完整或已变化/.test(data?.supplementError);
  // Keep old records intact while removing obsolete instructions from 1.4.1.
  const noticeText=s=>String(s||'').replace(/，(?:不使用事后行情补选|(?:今日|本期)不再补选|未补选股票)。?$/,'。');
  const badge='<em class="jb-edition">补选</em>';
  const buttons={today:'今日内参',archive:'往期复盘',settings:'设置'};
  const button=(key,label,style='jb-link')=>`<button type="button" data-do="brief:${key}" class="${style}">${label}</button>`;
  const link=(path,label,style='jb-link')=>`<a class="${style}" href="/brief/action/${path}">${label}</a>`;
  const line=(key,value)=>`<div class="jb-line"><span>${key}</span><b>${value}</b></div>`;
  const heading=(title,k='info',extra='')=>`<div class="jb-line"><h3>${icon(k,17)}${title}</h3>${extra}</div>`;
  const panel=(html,c='')=>`<section class="card jb-card ${c}">${html}</section>`;
  const caption=html=>`<p class="jb-caption">${html}</p>`;
  const hint=(msg,k='info')=>`<div class="jb-hint">${icon(k,16)}<span>${msg}</span></div>`;
  const empty=(title,message,action='',k='timer')=>panel(`<div class="jb-orb">${icon(k,26)}</div><h2>${title}</h2><p>${message}</p>${action}`,'jb-empty');
  let data=null,failed=false,ticket=0,lastLoad=0,page='today',date='',filter='',limit=20,pick=0,expanded=false,archiveY=0;
  function entry(){
    const x=getIssue(today()),show=previewFor(x);
    const label=failed?'读取异常 · 点此重试':!data?'正在读取今日记录':data.supplementing?'正在补选':
      show?(show.list.length?'初筛观察 '+show.list.length+' 只 · 未正式入选':'今日暂无观察对象'):
      canSupplement(x)&&!data.running?(oldScan()?'重新筛选查看结果':data.supplementError?'补选未完成 · 点此重试':'今日可补选 · '+(data.afterClose?'收盘行情':'当前行情')):
      x?(x.supplement?'补选 · ':'')+issueLabel(x)+' · '+(x.completed||x.date):
      data.running?'正在运行':data.enabled?data.next||'等待交易日 14:00':'每个交易日 14:00 · 去设置';
    return `<button type="button" data-do="briefOpen" class="jb-entry">
      ${icon('diary',24)}<span><b>金股内参</b><small>${esc(label)}</small></span>
      <em>试运行</em>${icon('next',18)}</button>`;
  }
  async function load(){
    const request=++ticket;
    lastLoad=Date.now();
    try{
      const state=await fetchJSON('/brief/state');
      if(request!==ticket)return;
      if(!dateOK(state?.today)||!Array.isArray(state.issues))throw Error();
      state.issues=state.issues.filter(x=>x?.mode==='trial'&&!x.demo&&dateOK(x.date));
      state.demo=state.demo?{...state.demo,mode:'demo'}:null;
      if(today()!==state.today&&page==='today'){pick=0;expanded=false}
      data=state;failed=false;
    }catch{
      if(request!==ticket)return;
      failed=true;
    }
    if(visible())render();
    else{
      const el=document.querySelector('.jb-entry');
      if(el)el.outerHTML=entry();
    }
  }
  function tick(){
    const now=Date.now();
    if(now-lastLoad>=(data?.running?10000:60000)||now<lastLoad||phase(now)!==phase(lastLoad)||
      today()!==cnDate()&&now-lastLoad>=5000)load();
  }
  function navigate(to,scroll=0){
    page=to;pick=0;expanded=false;render();window.scrollTo(0,scroll);
  }
  function open(target){
    date=dateOK(target)?target:'';
    archiveY=0;filter='';limit=20;
    // A notification can wake a WebView whose last state is from yesterday.
    const day=cnDate();
    if(data&&data.today!==day)data=null;
    navigate(date&&date!==day?'issue':'today');
    load();
  }
  function back(){
    if(page==='today')return false;
    if(page==='issue')navigate('archive',archiveY);
    else navigate('today');
    return true;
  }
  function rules(){
    sheet('briefRules','金股内参 · 试运行规则 v1.1',`
      <h3>独立筛选沪深 A 股</h3>
      <p>不受首页策略或排名影响。开启后，交易日按北京时间 13:40 准备数据，14:00 开始筛选，14:10 停止重试，15:12 更新复盘。手机省电、权限和网络状况可能导致延迟或错过。每天最多 2 只，允许空缺。</p>
      <h3>错过后如何补选</h3>
      <p>交易日 14:10 起，如当日未出刊、筛选超时或数据不足，可在“今日内参”手动补选，当天有效。无需开启自动出刊。已有入选名单或确认无股票达标时，不能再次筛选。</p>
      <p>收盘前使用当前行情，收盘后使用当日收盘行情。补选按实际时间留档，保留原有运行记录。补选入选股同样参与七日复盘。</p>
      <h3>先核对风险和基本面</h3>
      <p>排除 ST、退市、停牌和上市初期股票。要求成交额至少 1 亿元，当日涨跌幅绝对值低于 7%，市盈率大于 0 且不超过 60 倍。营收、净利润同比分别至少增长 10%、15%，净资产收益率和近四季经营现金流均为正。</p>
      <h3>再检查价格走势</h3>
      <p>现价高于 20 日均线，20 日均线高于 60 日均线。20 日、60 日涨幅均为正，分别不超过 20%、50%。120 日最大回撤不超过 30%。</p>
      <h3>怎样计分和排序</h3>
      <p>基础分上限 90 分。营收、净利润增长各占 15 分，净资产收益率、成交额、估值、20 日趋势、60 日趋势和回撤各占 10 分。</p>
      <p>本版消息合计最多加 4 分或减 6 分。总分达到 70 分才有资格入选。按总分、成交额从高到低排序，同分同额时按代码升序。排名使用原始分数，页面保留两位小数。</p>
      <h3>消息如何影响结果</h3>
      <p>常规出刊仅使用截至 14:00 已收到并核实的消息。补选会重新核查消息，核对时间可在核查记录中查看。公开公告索引只核对标题和时间，未逐篇查阅正文。若命中重大风险，直接剔除。关键公告无法核实的股票不入选。</p>
      <p>逐股查询时，只有股票代码匹配、可查到该股历史记录、查询覆盖本期且结果完整，才能将“本期未检索到新公告”按中性处理，公告计 0 分。核查记录会列出核对情况。</p>
      <p>公告标题命中风险信号减 5 分，否则公开公告中符合条件的积极信号加 3 分。本人导入的资料可用于核查和风险判断，不给积极信号加分。</p>
      <p>与公司或行业明确相关的国家统计局快讯中，下降信号减 1 分，符合条件的增长信号加 1 分。两类消息各自只调整一次，负面信号优先。快讯无法代替逐股公告核查。</p>
      <h3>初筛观察与正式入选有什么区别</h3>
      <p>没有正式入选股票时，今日页面可展示最多 2 只通过基本面和走势筛选的观察对象。基础分不含消息调整。请查看每只股票未入选的原因。观察名单仅供研究，不计入七日复盘。</p>
      <p>本地智能点评从已保存的指标和消息中提取要点，不能改变名单。</p>
      <h3>七日表现怎么算</h3>
      <p>从入选后的第一个交易日起计算。以当时的入选价为基准，观察 7 个交易日内最高、最低价格和第 7 日收盘涨跌幅。只汇总数据齐全的已完成样本。期间曾上涨不等于期末上涨。</p>
      <p>本功能为个人研究试运行，不是正式战绩。历史表现和评分无法保证收益。</p>`);
  }
  function priceRange(p){
    const {low,high,price}=p;
    const title=heading('前 20 个交易日价格区间','arrow','<small>元</small>');
    if(![low,high,price].every(v=>Number.isFinite(v)&&v>0)||low>high)return panel(title+caption('历史价格数据不足，暂不显示区间。'));
    const out=price>high?'高于区间上限':price<low?'低于区间下限':'';
    const pos=out?(price>high?100:0):low===high?50:100*(price-low)/(high-low);
    const marker=out?out+' · '+fmt(price):'入选 '+fmt(price);
    const rail=`<div class="jb-track" style="--pos:${pos}%" role="img" aria-label="${marker}">
      <b style="left:${Math.min(71,Math.max(29,pos))}%">${marker}</b><i></i></div>`;
    return panel(title+rail+`<div class="jb-line"><small>最低 ${fmt(low)}</small><small>最高 ${fmt(high)}</small></div>`+
      caption('不含入选当日。历史区间不代表目标价。'));
  }
  const stage=r=>r?.status==='done'?'已完成':r?.status==='tracking'?'跟踪中 · '+count(r.days)+'/7':'待核实';
  const stat=(title,value,style='')=>`<div><small>${title}</small><b class="${style}">${value}</b></div>`;
  const percent=(title,v)=>stat(title,pct(v),cls(v));
  function review(r={}){
    return panel(heading('七日复盘','pulse','<small>'+stage(r)+'</small>')+
      `<div class="jb-stats">${percent('期间最高',r.high)}${stat('最多下跌',Number.isFinite(r.low)?fmt(Math.max(0,-r.low),2)+'%':'—',cls(r.low<0?r.low:0))}${percent('第 7 日收盘',r.status==='done'?r.close:null)}</div>`+
      caption(r.status==='pending'?'数据尚未核实，暂不计入统计。':'相对入选价计算，从下一个交易日开始跟踪。'));
  }
  function originalRecord(x){
    const original=x.original;
    if(!x.supplement||!original)return '';
    return '<div class="jb-proof">'+heading('原运行记录','timer')+
      line('常规结果',esc(issueLabel(original)))+
      line('实际开始',esc(original.started||'无启动记录'))+
      (original.attempts?line('尝试次数',count(original.attempts)+' 次'):'')+
      (original.completed?line('结束时间',esc(original.completed)):'')+
      (original.reason?caption(esc(noticeText(original.reason))):'')+'</div>';
  }
  function audit(x,p,index){
    if(['missed','timeout'].includes(x.status)){
      return panel(heading('运行记录','timer')+line('计划开始','14:00:00')+
        line('实际开始',esc(x.started||'无启动记录'))+
        (x.attempts?line('尝试次数',count(x.attempts)+' 次'):'')+line('停止出刊','14:10:00'));
    }
    const sources=Array.isArray(p?.sources)?p.sources:[];
    const details=sources.map((s,i)=>{
      if(!s)return '';
      const title=esc(s.title||'核查依据');
      const source=x.mode==='trial'&&/^https:\/\//i.test(s.url)?
        link('source?date='+x.date+'&amp;pick='+index+'&amp;index='+i,title+icon('next',15),'jb-source'):`<b>${title}</b>`;
      const credit=s.provider==='国家统计局'?'引自国家统计局网站 www.stats.gov.cn':s.provider||'来源未标明';
      return `<section class="jb-proof">${source}${caption(esc(credit))}
        ${s.none?'':line('发布时间',esc(s.published||'—'))}${line('首次收到',esc(s.received||'—'))}${line('核实时间',esc(s.verified||'—'))}</section>`;
    }).join('');
    const individual=p?.individualThrough||x.individualThrough;
    let summary=p?sources.length+' 条来源':'有效报价 '+count(x.valid)+' / '+count(x.total);
    if(x.unchecked>0){
      summary=p?'另有 '+count(x.unchecked)+' 只因公告未核实被剔除':'公告未核实 · 剔除 '+count(x.unchecked)+' 只';
    }
    return panel(`<button type="button" class="jb-line jb-audit" data-do="brief:audit" aria-expanded="${expanded}">
      <b>核查记录</b><small>${summary} ${icon('next',16)}</small></button>`+
      (expanded?`<div class="jb-proof">${line('规则版本',esc(x.rule||'—'))}${line('有效报价 / 全市场',count(x.valid)+' / '+count(x.total))}
        ${x.started?line(x.supplement?'开始补选':'开始筛选',esc(x.started)+(x.attempts?' · '+count(x.attempts)+' 次尝试':'')):''}
        ${x.supplement&&x.completed?line('补选完成',esc(x.completed)):''}
        ${individual?line('逐股核查完成',esc(individual)):x.newsThrough?line('公告核对截至',esc(x.newsThrough)):''}
        ${x.quoteRequested?line('行情请求 / 收齐响应',esc(x.quoteRequested)+' / '+esc(x.quoteReceived||'—')):''}
        ${x.reportPeriod?line('财报期末',esc(x.reportPeriod)):''}
        ${line('全部达标',count(x.eligible)+' 只')}${line('核查剔除合计',count(x.excluded)+' 只')}${line('公告未核实',count(x.unchecked)+' 只')}
        ${line('必要指标不足',count(x.missing)+' 只')}${line('风险否决',count(x.vetoed)+' 只')}
        ${p?line('基础分',fmt(p.baseScore))+line('消息调整',(p.delta>0?'+':'')+fmt(p.delta))+line('筛选分数',fmt(p.score))+caption(esc(p.reason||'')):''}
        ${p&&x.reason?caption(esc(x.reason)):''}</div>${originalRecord(x)}${details}`:''),'jb-check');
  }
  function supplement(x){
    const busy=data.supplementing, error=!busy&&data.supplementError;
    const legacy=error&&oldScan();
    const title=busy?'正在补选':legacy?'重新筛选查看结果':error?'补选未完成':x?issueLabel(x):'今天还没有出刊';
    const basis=data.afterClose?'当日收盘行情':'当前行情';
    const progress=busy?data.message||'正在核对沪深 A 股行情与公告，完成后自动更新。':
      legacy?'上次未保存名单。重新筛选后，可以查看入选结果或初筛观察。':error;
    const info=progress?esc(noticeText(progress)):
      '使用'+basis+'补选，仅限今天。<br>最多入选 2 只，按实际时间留档。';
    const action=busy||data.running?caption(busy?'请保持联网':'当前任务结束后即可补选'):
      link('supplement',icon('refresh',17)+(legacy?'重新筛选':error?'重试补选':'立即补选'),'primary');
    return panel(`<div class="jb-orb${busy?' spin':''}">${icon(busy?'refresh':legacy?'list':error?'risk':'timer',26)}</div>
      <div role="status"><h2>${esc(title)}</h2><p>${info}</p></div>
      ${action}${button('rules','查看筛选规则')}`,'jb-empty jb-supplement');
  }
  function observations(x,{report:r,list,manual}){
    const at=r.at||r.quoteReceived||r.completed;
    const basis=r.quoteBasis==='close'?'收盘行情':'盘中行情';
    const meta=`<div class="jb-line jb-meta"><b>${esc(r.date)}${manual?badge:''}</b><span>${basis}${at?' · '+esc(at):''}</span></div>`;
    const rows=list.map(p=>`<section class="jb-observation">
      <button class="jb-line" data-do="detail:${p.id}" aria-label="查看${esc(p.name||p.id)}当前行情">
        <span><strong>${esc(p.name||p.id)}${icon('next',16)}</strong><small>${p.id.slice(2)} · 基础分 ${fmt(p.baseScore)}</small></span>
        <span><b>${fmt(p.price)}</b><small>${esc(p.quoteTime||'—')} 报价</small></span>
      </button>
      <p>${esc(p.reason||'通过基本面和走势初筛。')}</p>
      <div class="jb-hold">${icon('info',15)}<span>${esc(p.previewReason||'尚未通过全部入选条件')}</span></div>
      ${p.risk?caption(esc(p.risk)):''}
    </section>`).join('');
    const summary=list.length?'未正式入选，不计入七日复盘。':'本次没有可展示的观察对象。'+esc(r.reason||'');
    const stale=data.supplementError&&!oldScan()&&!data.supplementing;
    const results=panel(heading('初筛观察 · '+list.length+' 只','list','<small>正式入选 0 只</small>')+caption(summary)+
      (stale?hint('本次更新失败，显示'+(at?' '+esc(at)+' 的':'上次')+'结果。'+esc(data.supplementError),'risk'):'')+rows,'jb-observations');
    const busy=data.supplementing;
    const action=canSupplement(x)?busy?hint(esc(data.message||'正在重新核查，完成后自动更新。'),'refresh'):
      data.running?'':link('supplement',icon('refresh',16)+(manual?'重新核查':'立即补选'),'jb-link'):'';
    const proof=r===data.supplementPreview?{...r,supplement:true,original:x}:r;
    return meta+results+audit(proof,null,0)+action;
  }
  function issue(x){
    const list=picks(x),i=pick<list.length?pick:0,p=list[i];
    const dateText=esc(x.date);
    const label=x.supplement?'完成':x.status==='published'?(x.delayed?'延迟出刊':'出刊'):
      x.status==='missed'||x.status==='timeout'?'截止':'完成';
    const time=x.completed?esc(x.completed)+' '+label+' · ':'';
    const header=`<div class="jb-line jb-meta"><b>${dateText}${x.supplement?badge:''}</b><span>${time}${esc(issueLabel(x))}</span></div>`+
      (x.supplement?caption((x.quoteBasis==='close'?'当日收盘行情':'盘中行情')+' · 按实际补选时间记录'):'');
    if(!p){
      const body=canSupplement(x)?supplement(x):empty(esc(issueLabel(x)),esc(noticeText(x.reason)||'没有可展示的入选记录。'),
        button('rules','查看筛选规则'),x.status==='empty'?'check':'info');
      return header+body+audit(x,null,0);
    }
    const selector=list.length>1?`<div class="tabs jb-picks" role="group" aria-label="本期入选股票">${list.map((v,j)=>
      `<button type="button" aria-pressed="${i===j}" class="${j===i?'active':''}" data-do="brief:pick:${j}">${esc(v.name||v.id)}</button>`).join('')}</div>`:'';
    const canOpen=x.mode==='trial'&&Engine.isStock(p.id);
    const code=x.mode==='demo'?'模拟':esc(String(p.id||'').replace(/^(sh|sz)/,''));
    const text=`<strong>${esc(p.name||code)}${canOpen?icon('next',17):''}</strong><small>${code} · ${esc(p.board||'沪深 A 股')}</small>`;
    const name=canOpen?`<button data-do="detail:${p.id}" aria-label="查看${esc(p.name)}当前行情">${text}</button>`:`<div>${text}</div>`;
    const price=`<div class="jb-line jb-name">${name}<div><span>入选价</span> <b>${fmt(p.price)}</b><small>${esc(p.quoteTime||'—')} 报价</small></div></div>`;
    const credit=Array.isArray(p.sources)&&p.sources.some(s=>s?.provider==='国家统计局')?caption('引自国家统计局网站 www.stats.gov.cn'):'';
    const why=panel(heading('为什么入选','diary','<small class="jb-accent">'+(p.comment?'本地智能点评':'规则说明')+'</small>')+
      `<p>${esc(p.comment||p.reason||'暂无入选说明')}</p><div class="jb-risk">${icon('risk',16)}<span><b>主要风险</b>　${esc(p.risk||'风险资料不足，请核实原始公告。')}</span></div>`+credit);
    return header+selector+price+why+priceRange(p)+audit(x,p,i)+(x.mode==='demo'&&!p.review?'':review(p.review||{}));
  }

  function schedule(){
    const pending=data.supplementing?'补选进行中':data.running?'任务进行中':data.enabled?'自动出刊已开启':'自动出刊未开启';
    const regular=!data.running&&!getIssue(today())&&['before','regular'].includes(phase(Date.now()));
    return panel(heading(pending,'timer',button('settings','管理'+icon('next',14)))+
      caption(esc(data.next||'每个交易日 14:00 开始，失败时重试至 14:10。'))+
      (data.enabled&&!data.exact?hint('未获得精确定时权限，系统将尽力执行，任务可能延后。','risk'):'')+
      (data.message&&!data.supplementing?caption(esc(noticeText(data.message))):'')+
      `<div class="jb-row">${data.running?button('refresh','刷新状态','secondary'):link('prepare','准备数据与更新复盘','secondary')}
      ${regular?link('run','尝试出刊','jb-link'):''}</div>`+
      (regular?caption('仅在交易日 14:00 至 14:10 内尝试出刊。'):'')+
      (!data.enabled&&!data.running&&canSupplement(getIssue(today()))?link('enable','开启每日内参'):''),
      'jb-schedule');
  }
  function current(){
    const x=getIssue(today()),show=previewFor(x);
    const intro=data.running?'正在处理内参任务':data.enabled?'等待下期内参':'开启自动出刊';
    const notice=data.running?'处理完成后自动更新。':data.enabled?'如遇休市，当天不出刊。':'交易日 14:00 从沪深 A 股中独立筛选 0～2 只，最多重试至 14:10。';
    const title=data.running||data.enabled?button('refresh','刷新状态','secondary'):link('enable','开启每日内参','primary');
    const body=show?observations(x,show):x?issue(x):canSupplement(null)?supplement(null):empty(intro,notice,title,'diary');
    const news=!show&&(!x||x.status==='insufficient')?newsCard():'';
    return body+news+schedule()+
      (data.demo?button('demo','查看虚构示例'+icon('next',15),'jb-demo'):'')+
      (data.backup?.pending||data.backup?.error?button('settings',icon('risk',15)+' 备份待处理 · 查看设置','jb-demo'):
        !data.backup?.configured?button('settings','设置本地自动备份'+icon('next',15),'jb-demo'):'');
  }
  function newsCard(){
    if(page==='today'&&canSupplement(getIssue(today())))return panel(heading('新闻与公告','list')+
      caption('补选时自动核对最新公告的标题和时间。无法核实关键公告的股票将被剔除。'));
    return panel(heading('新闻与公告','list')+caption(esc(data.news||'请先导入已核实的资料。'))+
      caption('交易日 14:00 前可补充本人核查记录。关键公告无法核实的股票将被剔除。所有候选都无法核实时，暂停推荐。')+
      link('news',icon('plus',17)+' 导入核查资料','jb-link'));
  }
  function settings(){
    const backup=data.backup||{};
    const scheduleLink=(path,title,ok)=>link(path,`<span>${title}</span><b>${ok?'已允许':'去授权'} ${icon('next',15)}</b>`,'jb-setting');
    return hint('个人研究试运行，无正式战绩。仅使用已有资源与可用资料，不自动开通付费服务。')+
      panel(link(data.enabled?'disable':'enable',`<b>交易日 14:00 自动出刊</b><span class="jb-dot ${data.enabled?'jb-on':''}">${data.enabled?'已开启':'已关闭'}</span>`,'jb-setting')+
      caption(esc(data.next||'失败时自动重试至 14:10。'))+
      caption('开启后，交易日 13:40 准备数据，15:12 更新七日复盘。')+
      scheduleLink('exact','精确定时权限',data.exact)+scheduleLink('notify','通知权限',data.notify)+
      caption('锁屏、省电或网络限制可能影响准时运行。通知关闭时仍可在应用内查看记录。')+
      (data.message?hint(esc(noticeText(data.message)),'timer'):'')+
      link('prepare','准备数据与更新复盘','jb-link'))+newsCard()+
      panel(heading('本地自动备份','diary','<small>'+(backup.configured?backup.pending||backup.error?'待备份':'已设置':'未设置')+'</small>')+
      caption('保留全部往期内参，出刊或复盘数据更新后自动备份。备份不含持仓和笔记。')+
      link('folder',`<span>${backup.configured?'备份文件夹':'选择本地文件夹'}</span><b>${esc(backup.folder||'去选择')} ${icon('next',15)}</b>`,'jb-setting')+
      line('最近成功',esc(backup.last||'暂无'))+
      (backup.error?hint(esc(backup.error),'risk'):'')+
      `<div class="jb-row">${backup.configured?link('backup','立即备份','secondary'):''}${link('restore','导入备份','secondary')}</div>`+
      caption('重装后可从备份恢复。换机前请复制到新手机。本机损坏时同机副本也可能丢失。'))+
      button('rules','查看试运行筛选规则'+icon('next',16),'jb-demo');
  }
  function summary(){
    const s=data.summary||{};
    const ratio=n=>s.done>0&&Number.isInteger(n)?fmt(n*100/s.done,2)+'%':'暂无样本';
    return panel(heading('七日表现','pulse','<small>试运行 · 已完成 '+count(s.done)+' 只</small>')+
      `<div class="jb-stats">${stat('期末上涨占比',ratio(s.up))}${percent('平均期末涨幅',s.avg)}${percent('期间最差表现',s.worst)}</div>`+
      caption('仅统计满 7 个交易日且数据齐全的入选记录。跟踪中 '+count(s.tracking)+' 只，待核实 '+count(s.pending)+' 只。')+
      line('第 7 日收盘上涨',count(s.up)+' / '+count(s.done)+' 只')+line('期间曾上涨',count(s.hit)+' / '+count(s.done)+' 只')+
      line('无达标股 / 有效筛选日',count(s.emptyDays)+' / '+count(s.validDays)+' 天')+
      line('其中手动补选',count(s.supplements??data.issues.filter(x=>x.supplement).length)+' 期')+
      line('失败日（含错过和数据不足）',count(s.failedDays??data.issues.filter(x=>!['published','empty'].includes(x.status)).length)+' 天'));
  }
  function archive(){
    const items=filter?data.issues.filter(x=>x.date===filter):data.issues;
    const search=`<div class="jb-row jb-filter"><label for="jb-date">按日期</label><input type="date" id="jb-date" max="${today()}" value="${filter}">
      ${button('all','全部')}</div>`;
    const list=items.slice(0,limit).map(x=>{
      const names=picks(x).map((p,i)=>`<span class="jb-line"><b>${esc(p.name||p.id)}</b><span>${stage(p.review)}
        ${p.review?.status==='done'?`<strong class="${cls(p.review.close)}">${pct(p.review.close)}</strong>`:''}</span></span>`).join('');
      const label=x.status==='empty'?'无股票达标':issueLabel(x);
      return button('issue:'+x.date,`<span class="jb-line"><b>${x.date}${x.supplement?badge:''}</b><span>${esc(label)} ${icon('next',15)}</span></span>
        ${x.supplement?'<small>'+esc(x.completed)+' 补选完成</small>':''}
        ${names||`<small>${esc(noticeText(x.reason)||'未推荐')}</small>`}`,'card jb-card jb-item');
    }).join('');
    return summary()+search+(list||empty('暂无往期记录',filter?'该日期没有留档。':'出刊、无股票达标和未完成的记录都会在这里保留。','', 'diary'))+
      (items.length>limit?button('more','查看更多 · 剩余 '+(items.length-limit)+' 期','jb-demo'):'');
  }
  function view(){
    const detail=page==='issue'||page==='demo';
    const backLabel=page==='issue'?'往期':page==='today'?'首页':'今日';
    const title=page==='demo'?'虚构示例':page==='issue'?'往期内参':'金股内参';
    const header=`<header class="jb-top"><div class="jb-head">
      <button data-do="back">${icon('back',17)}${backLabel}</button>
      <h1>${title}</h1>${button('rules',icon('info',16)+' 规则')}</div>
      <div class="jb-stamp">${page==='demo'?'模拟数据 · 不保存，不参与统计':'试运行 · 沪深 A 股 · 北京时间'}</div></header>`;
    const tabs=detail?'':`<div class="tabs jb-tabs" role="group" aria-label="内参栏目">${Object.keys(buttons).map(k=>
      `<button data-do="brief:${k}" aria-pressed="${k===page}" class="${page===k?'active':''}">${buttons[k]}</button>`).join('')}</div>`;
    let body;
    if(failed)body=empty('未能读取内参','请重试。读取失败不代表本期没有股票达标。',button('refresh','重新读取','primary'),'risk');
    else if(!data)body=empty('正在读取内参','正在核对本机记录。');
    else if(detail){
      const x=page==='demo'?data.demo:getIssue(date);
      body=x?issue(x):empty('未找到这期内参','请选择其他日期。',button('archive','查看往期'));
    }else body=({today:current,settings,archive})[page]();
    return header+`<section class="body jb-body">${tabs}${body}<div class="foot">${page==='demo'?'虚构示例，不计入往期记录。':'仅供个人研究 · 试运行数据不代表正式战绩。'}</div></section>`;
  }
  function action(act){
    const [,key,value]=act.split(':');
    switch(key){
      case 'refresh':load();toast('正在刷新内参状态');return;
      case 'today':case 'archive':case 'settings':case 'demo':navigate(key);return;
      case 'issue':if(!dateOK(value))return;archiveY=window.scrollY;date=value;navigate('issue');return;
      case 'rules':rules();return;
      case 'pick':pick=Number(value);expanded=false;break;
      case 'audit':expanded=!expanded;break;
      case 'all':filter='';limit=20;break;
      case 'more':limit+=20;break;
      default:return;
    }
    render();
  }
  function change(el){
    if(el.id!=='jb-date')return;
    filter=dateOK(el.value)?el.value:'';
    limit=20;render();
  }
  return {entry,open,view,action,change,back,load,tick};
}
