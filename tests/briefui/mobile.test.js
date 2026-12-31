'use strict';
// Set BRIEF_CHROME to Google Chrome/Edge and install playwright to run.
const test=require('node:test'),assert=require('node:assert/strict'),path=require('node:path');
let chromium;
try{({chromium}=require('playwright'))}catch{}
const base='https://app.investdesk.invalid', dir=path.join(__dirname,'../../app/src/main/assets');
const today='2026-12-30';
const pick={id:'sh600000',board:'沪市主板',price:18.60,name:'示例智造',quoteTime:'14:08:25',baseScore:72.456,delta:2,score:74.456,
  low:16.8,high:19.8,reason:'业绩增长，现价高于二十日均线。',risk:'交付周期存在不确定性。',
  sources:[{title:'订单公告',provider:'示例',url:'https://example.org/info',published:'13:00',received:'13:10',verified:'13:20'},
    {title:'示例行业统计',provider:'国家统计局',url:'https://www.stats.gov.cn/sj/zxfb/202612/t20261229_1966200.html',
     published:'2026-12-29 15:00:00',received:'2026-12-30 13:41:20',verified:'2026-12-30 13:41:22'}],
  review:{status:'tracking',days:3,high:8,low:-2}};
const issue={mode:'trial',date:today,completed:'14:09:01',status:'published',reason:'测试记录',unchecked:1,missing:2,vetoed:1,excluded:4,
  rule:'试验版',total:5200,valid:5010,eligible:3,picks:[pick,{...pick,id:'sz300001',name:'示例光学',price:22,
    comment:'本地测试点评',review:{status:'done',days:7,high:6,low:-1.1,close:1.12},
    sources:[{title:'<img src="test">',url:'javascript:alert(1)'}]}]};
const demo={...issue,mode:'demo',date:'2026-11-03',picks:[{...pick,name:'纯示例'}]};
const fixture={enabled:true,notify:false,exact:false,running:false,today,next:'今天 14:00',news:'待核查',demo,
  issues:[issue,demo,{date:'2026-12-29',status:'insufficient',reason:'关键公告无法核实',mode:'trial',picks:[]}],
  summary:{done:1,pending:0,tracking:1,up:1,avg:1.12,worst:-1.1,hit:1,emptyDays:0,validDays:1},
  backup:{configured:true,pending:true,last:'2026-12-29 15:00:00',folder:'投研台备份',error:'权限已失效'}};
const options={skip:!chromium||!process.env.BRIEF_CHROME};
async function openPage(t,width,clock){
  const state=structuredClone(fixture);
  const browser=await chromium.launch({executablePath:process.env.BRIEF_CHROME,headless:true});
  t.after(()=>browser.close());
  const page=await browser.newPage({viewport:{width,height:780},isMobile:true,hasTouch:true});
  if(clock){
    const at=new Date(today+'T'+clock+'+08:00');
    await page.clock.install({time:new Date(+at-10000)});
    await page.clock.pauseAt(at);
  }else await page.clock.setFixedTime(new Date(today+'T15:30:00+08:00'));
  const errors=[];
  page.on('pageerror',err=>errors.push(err.message));
  page.setDefaultTimeout(3500);
  await page.route('**/*',route=>{
    const u=new URL(route.request().url()),file=u.pathname.slice(1);
    if(u.origin!==base)return route.abort();
    if(file==='brief/state')return route.fulfill({json:state});
    if(/^[a-z]+\.(html|css|js)$/.test(file))return route.fulfill({path:path.join(dir,file)});
    return route.fulfill({json:{}});
  });
  const click=key=>page.locator('[data-do="'+key+'"]').first().click();
  const text=()=>page.locator('#app').innerText();
  const back=()=>page.evaluate(()=>window.onDeviceBack());
  async function check(name){
    assert.deepEqual(errors,[]);
    assert.ok(await page.evaluate(()=>document.body.scrollWidth<=window.innerWidth),name);
    if(process.env.BRIEF_SHOTS)await page.screenshot({path:path.join(process.env.BRIEF_SHOTS,name+'.png'),fullPage:true});
  }
  await page.goto(base+'/index.html');
  await page.locator('.jb-entry').waitFor();
  return {page,state,errors,click,text,back,check};
}
const missed={date:today,mode:'trial',status:'missed',completed:'14:10:00',
  reason:'截止前没有运行记录，不使用事后行情补选。',picks:[]};
const supplementPath='a[href="/brief/action/supplement"]';
const observer={id:'sh600000',name:'示例智造',price:18.6,quoteTime:'15:00:00',baseScore:68.129,
  reason:'营收同比增长 37.1%，净利润同比增长 60.5%，近四季经营现金流为正。现价高于 20 日均线，近 20 日上涨 5.2%。',
  risk:'近 120 日最大回撤 12.5%。历史区间不代表未来涨跌范围。',previewReason:'关键公告尚未核实'};
const preview={date:today,quoteBasis:'close',at:'15:31:34',total:5225,valid:5218,excluded:14,
  missing:9,unchecked:5,vetoed:0,reviewed:0,eligible:0,status:'insufficient',picks:[],
  preview:[observer,{...observer,id:'sz300001',name:'示例光学',price:122.45,baseScore:67.921,previewReason:'综合分未达到 70 分'}]};
test('内参 · 补选显示两只初筛观察、个股详情和未入选原因，不混入正式记录',options,async t=>{
  const {page,state,click,text,check,back}=await openPage(t,360);
  const refresh=()=>page.evaluate(()=>window.refreshBrief());
  const run=page.locator(supplementPath);
  Object.assign(state,{issues:[],canSupplement:true,afterClose:true,enabled:false,
    supplementError:'15:31:34 核对 5225 只，5218 只有效报价。部分必要数据尚未核实，暂停推荐。'});
  await click('briefOpen');await refresh();
  assert.equal(await run.innerText(),'重新筛选');
  assert.match(await text(),/重新筛选查看结果/);
  assert.doesNotMatch(await text(),/补选未完成|示例智造/);
  state.supplementError='公告索引不完整或已变化';
  await refresh();
  assert.equal(await run.innerText(),'重新筛选');
  Object.assign(state,{supplementPreview:preview,supplementError:''});
  await refresh();
  const value=await text();
  assert.match(value,/初筛观察 · 2 只/);
  assert.match(value,/15:31:34/);
  assert.match(value,/未正式入选，不计入七日复盘/);
  assert.match(value,/示例智造[\s\S]*600000[\s\S]*68\.13[\s\S]*18\.60[\s\S]*关键公告尚未核实/);
  assert.match(value,/示例光学[\s\S]*300001[\s\S]*67\.92[\s\S]*122\.45[\s\S]*综合分未达到/);
  assert.doesNotMatch(value,/补选未完成|重试补选|入选价|开始跟踪|暂停推荐/);
  const buttons=page.locator('.jb-observation button');
  assert.equal(await buttons.count(),2);
  const second=await buttons.nth(1).boundingBox();
  assert.ok(second.y+second.height<=page.viewportSize().height);
  assert.equal(await run.innerText(),'重新核查');
  await check('supplement-preview');
  await click('detail:sz300001');await back();
  assert.equal(await buttons.count(),2);
  await click('brief:audit');
  assert.match(await text(),/5218 \/ 5225/);
  assert.match(await text(),/必要指标不足\s*9 只/);
  assert.match(await text(),/公告未核实\s*5 只/);
  await click('brief:archive');
  assert.doesNotMatch(await text(),/示例智造|示例光学/);
  await back();await back();
  assert.match(await page.locator('.jb-entry').innerText(),/初筛观察 2 只/);
  await click('briefOpen');
  Object.assign(state,{issues:[missed],supplementing:true,running:true,message:'核查进行中'});
  await refresh();
  assert.match(await text(),/核查进行中/);
  assert.equal(await run.count(),0);
  Object.assign(state,{supplementing:false,running:false,supplementError:'公告请求超时',message:''});
  await refresh();
  assert.match(await text(),/本次更新失败，显示 15:31:34 的结果。公告请求超时/);
  assert.equal(await buttons.count(),2);
  Object.assign(state,{issues:[issue],supplementing:false,running:false,message:''});
  await refresh();
  assert.equal(await buttons.count(),0);
  assert.match(await text(),/入选 2 只/);
  assert.equal(await run.count(),0);
});
test('内参 · 仅展示当日有效初筛，区分空缺、失效和补选覆盖',options,async t=>{
  const {page,state,click,text,check}=await openPage(t,320);
  const refresh=()=>page.evaluate(()=>window.refreshBrief());
  const daily={...preview,mode:'trial',quoteBasis:undefined,at:undefined,completed:'14:10:00',
    preview:[{...observer,name:'<测试>',quoteTime:'14:08:00',previewReason:'<img src="bad">'},
      {...observer,id:'sz300001" onclick="alert(1)'},{...observer,baseScore:null}]};
  Object.assign(state,{issues:[daily],canSupplement:true,supplementPreview:{...preview,date:'2026-12-29'}});
  await click('briefOpen');await refresh();
  assert.match(await text(),/初筛观察 · 1 只/);
  assert.match(await text(),/<测试>/);
  assert.equal(await page.locator('.jb-observation img').count(),0);
  assert.doesNotMatch(await text(),/示例智造|示例光学/);
  state.supplementPreview=preview;
  await refresh();
  assert.match(await text(),/示例智造/);
  assert.doesNotMatch(await text(),/<测试>/);
  await page.addStyleTag({content:'body{-webkit-text-size-adjust:130%!important}'});
  await check('preview-large-320');
  state.issues=[{...daily,status:'empty',preview:[],reason:'没有通过初筛的股票。'}];
  await refresh();
  assert.match(await text(),/没有通过初筛的股票/);
  assert.doesNotMatch(await text(),/示例智造|示例光学/);
  assert.equal(await page.locator(supplementPath).count(),0);
  state.issues=[];
  state.supplementPreview={...preview,mode:'demo'};
  await refresh();
  assert.doesNotMatch(await text(),/示例智造|示例光学/);
});
test('内参 · 逐股核查无新公告保留核查时间，避免伪造发布时间和来源链接',options,async t=>{
  const {page,state,click,text,check}=await openPage(t,360);
  const proof={provider:'公开公告索引',title:'逐股核查 · 本期未检索到新公告（已核对 12 条记录）',
    none:true,url:'',published:'—',received:'15:19:13',verified:'15:19:14'};
  state.issues=[{...issue,supplement:true,quoteBasis:'close',newsThrough:'15:19:00',individualThrough:'15:19:14',
    completed:'15:19:25',unchecked:0,picks:[{...pick,quoteTime:'15:00:00',sources:[proof],delta:0,score:pick.baseScore}]}];
  await click('briefOpen');await page.evaluate(()=>window.refreshBrief());
  await click('brief:audit');
  assert.match(await text(),/逐股核查完成\s*15:19:14/);
  assert.match(await text(),/本期未检索到新公告（已核对 12 条记录）/);
  assert.match(await text(),/消息调整\s*0\.00/);
  assert.doesNotMatch(await text(),/发布时间/);
  assert.equal(await page.locator('.jb-source').count(),0);
  await check('individual-proof');
  await click('brief:rules');
  assert.match(await page.locator('.sheet.briefRules').innerText(),/结果完整.*按中性处理，公告计 0 分/);
});
test('内参 · 当日可补选，展示进度、失败重试与原始记录',options,async t=>{
  const {page,state,click,text,check,back}=await openPage(t,360);
  const refresh=()=>page.evaluate(()=>window.refreshBrief());
  await page.clock.setFixedTime(new Date(today+'T14:22:00+08:00'));
  Object.assign(state,{issues:[missed],next:'下期 2026-12-31 14:00 · 北京时间',canSupplement:true,
    message:'已记录未完成的交易日，未补选股票。'});
  await refresh();
  assert.match(await page.locator('.jb-entry').innerText(),/今日可补选/);
  await click('briefOpen');await refresh();
  const run=page.locator(supplementPath);
  assert.equal(await run.innerText(),'立即补选');
  assert.match(await text(),/错过本期/);
  assert.match(await text(),/当前行情/);
  assert.doesNotMatch(await text(),/不使用事后行情|未补选股票|尝试出刊/);
  const bound=await run.boundingBox();
  assert.ok(bound.height>=44&&bound.y+bound.height<=page.viewportSize().height);
  await check('supplement-missed');
  Object.assign(state,{canSupplement:false,supplementing:true,running:true,message:'正在核对补选公告…'});
  await refresh();
  assert.match(await text(),/正在补选/);
  assert.match(await text(),/正在核对补选公告/);
  assert.equal(await page.locator(supplementPath+',a[href="/brief/action/run"]').count(),0);
  await check('supplement-running');
  Object.assign(state,{canSupplement:true,supplementing:false,running:false,message:'',supplementError:'公告请求超时，请检查网络后重试。'});
  await refresh();
  assert.equal(await run.innerText(),'重试补选');
  assert.match(await text(),/公告请求超时/);
  await check('supplement-retry');
  const success={...issue,supplement:true,delayed:true,started:'14:21:01',completed:'14:21:50',
    newsThrough:'14:21:13',original:missed,quoteBasis:'live',picks:[{...pick,quoteTime:'14:21:35'}]};
  // Defend against a stale eligibility flag after a successful publication.
  Object.assign(state,{issues:[success],supplementError:''});
  state.summary.supplements=1;
  await refresh();
  assert.equal(await run.count(),0);
  assert.match(await text(),/14:21:50 完成/);
  assert.match(await text(),/盘中行情/);
  assert.match(await text(),/14:21:35 报价/);
  assert.doesNotMatch(await text(),/延迟出刊|尝试出刊|不使用事后行情/);
  await check('supplement-live');
  await click('brief:audit');
  assert.match(await text(),/公告核对截至\s*14:21:13/);
  assert.match(await text(),/开始补选\s*14:21:01/);
  assert.match(await text(),/补选完成\s*14:21:50/);
  assert.match(await text(),/原运行记录[\s\S]*错过本期[\s\S]*14:10:00/);
  assert.doesNotMatch(await text(),/不使用事后行情/);
  await check('supplement-proof');
  await click('brief:archive');
  assert.match(await text(),/其中手动补选\s*1 期/);
  assert.equal(await page.locator('.jb-item .jb-edition').innerText(),'补选');
  assert.match(await text(),/14:21:50 补选完成/);
  await click('brief:issue:'+today);
  assert.match(await text(),/盘中行情/);
  assert.equal(await run.count(),0);
  await back();await back();
  await click('brief:rules');
  assert.match(await page.locator('.sheet.briefRules').innerText(),/当天有效/);
  await back();
  state.issues=[{...success,quoteBasis:'close',completed:'15:22:22',status:'empty',picks:[],reason:'无达标股票'}];
  await refresh();
  assert.match(await text(),/当日收盘行情/);
  assert.match(await text(),/今日无股票达标/);
  assert.equal(await run.count(),0);
  assert.equal(await page.locator('.jb-name').count(),0);
  await check('supplement-empty');
});
test('内参 · 未开启自动出刊、超时和数据不足可补选，往期与休市日禁用',options,async t=>{
  const {page,state,click,text,check,back}=await openPage(t,320);
  const refresh=()=>page.evaluate(()=>window.refreshBrief());
  Object.assign(state,{issues:[],enabled:false,next:'',afterClose:true,canSupplement:true});
  await click('briefOpen');await refresh();
  await page.addStyleTag({content:'body{-webkit-text-size-adjust:130%!important}'});
  const run=page.locator(supplementPath);
  assert.equal(await run.innerText(),'立即补选');
  assert.match(await text(),/当日收盘行情/);
  assert.equal(await page.locator('a[href="/brief/action/enable"]').count(),1);
  await check('supplement-disabled-320-large');
  for(const status of ['timeout','insufficient']){
    state.issues=[{...missed,status,reason:'前次未能出刊，今日不再补选。'}];
    await refresh();
    assert.equal(await run.innerText(),'立即补选');
    assert.doesNotMatch(await text(),/不再补选/);
  }
  state.issues=[{...missed,date:'2026-12-29'}];
  await refresh();
  await click('brief:archive');await click('brief:issue:2026-12-29');
  assert.match(await text(),/错过本期/);
  assert.equal(await run.count(),0);
  await back();await back();
  state.canSupplement=false;
  await refresh();
  assert.equal(await run.count(),0);
  await check('supplement-unavailable');
});
test('内参 · 停留页面跨越 14:10、收盘及午夜时更新补选入口',options,async t=>{
  const {page,state,click,text}=await openPage(t,360,'14:09:56');
  Object.assign(state,{issues:[],canSupplement:false,afterClose:false});
  await click('briefOpen');await page.evaluate(()=>window.refreshBrief());
  const run=page.locator(supplementPath);
  assert.equal(await run.count(),0);
  assert.equal(await page.locator('a[href="/brief/action/run"]').count(),1);
  Object.assign(state,{issues:[missed],canSupplement:true});
  await page.clock.fastForward(5000);
  await run.waitFor();
  assert.match(await text(),/当前行情/);
  state.afterClose=true;
  await page.clock.fastForward(50*60000);
  await page.locator('.jb-supplement').getByText(/当日收盘行情/).waitFor();
  await page.clock.fastForward(9*3600000-4000);
  await page.evaluate(()=>window.refreshBrief());
  assert.equal(await run.count(),1);
  Object.assign(state,{today:'2026-12-31',canSupplement:false,afterClose:false});
  await page.clock.fastForward(5000);
  await run.waitFor({state:'detached'});
  assert.doesNotMatch(await text(),/错过本期|立即补选/);
});
test('内参 · 只展示核实通过的股票，全部缺失时显示数据不足',options,async t=>{
  const {page,state,click,text,check}=await openPage(t,360);
  state.issues=[{...issue,delayed:true,eligible:1,excluded:1,missing:0,vetoed:0,picks:[pick],
    reason:'通过筛选 1 只，入选 1 只。关键公告无法核实 1 只。'}];
  await click('briefOpen');
  await page.evaluate(()=>window.refreshBrief());
  await page.locator('.jb-name').waitFor();
  assert.match(await text(),/延迟出刊 · 入选 1 只/);
  assert.match(await text(),/另有 1 只因公告未核实被剔除/);
  assert.equal(await page.locator('.jb-picks').count(),0);
  await check('verified-one');
  await click('brief:audit');
  assert.match(await text(),/公告未核实\s*1 只/);
  assert.doesNotMatch(await text(),/示例光学/);
  state.issues=[{...state.issues[0],status:'insufficient',unchecked:2,eligible:0,excluded:2,picks:[],
    reason:'关键公告均无法核实，暂停推荐。'}];
  await page.evaluate(()=>window.refreshBrief());
  assert.match(await text(),/数据不足/);
  assert.match(await text(),/剔除 2 只/);
  assert.equal(await page.locator('.jb-name,.jb-track,.jb-picks,.jb-stats,.jb-source').count(),0);
  assert.doesNotMatch(await text(),/示例智造|示例光学|今日无股票达标/);
  await check('unverified-all');
});
test('内参 · WebView 窄屏、往期、导航、备份与模拟隔离',options,async t=>{
  const {page,state,errors,click,text,back,check}=await openPage(t,320);
  await check('home');
  await click('briefOpen');
  await page.locator('.jb-name').waitFor();
  await check('today');
  const value=await text();
  assert.ok(value.indexOf('为什么入选')<value.indexOf('主要风险')&&value.indexOf('主要风险')<value.indexOf('交易日价格区间'));
  assert.match(value,/14:09:01/);assert.match(value,/14:08:25/);assert.match(value,/另有 1 只因公告未核实被剔除/);
  assert.match(value,/引自国家统计局网站 www.stats.gov.cn/);
  await click('brief:audit');assert.match(await text(),/74\.46/);
  assert.match(await text(),/2026-12-30 13:41:22/);
  assert.equal(await page.locator('.jb-source').nth(1).getAttribute('href'),'/brief/action/source?date='+today+'&pick=0&index=1');
  await check('sources');
  await click('brief:pick:1');await click('brief:audit');await check('second');
  assert.match(await text(),/高于区间上限/);assert.match(await text(),/\+1.12%/);
  assert.equal(await page.locator('img,.jb-source').count(),0);
  await click('detail:sz300001');await back();assert.match(await text(),/本地测试点评/);
  await click('brief:archive');await check('archive');
  assert.match(await text(),/期末上涨占比\s*100\.00%/);
  assert.match(await text(),/失败日[^0-9]*1 天/); // Fallback for state without failedDays, excluding demo.
  assert.equal(await page.locator('.jb-item').count(),2);assert.doesNotMatch(await text(),/纯示例/);
  await page.locator('#jb-date').fill('2026-12-29');assert.equal(await page.locator('.jb-item').count(),1);
  await click('brief:issue:2026-12-29');assert.match(await text(),/数据不足/);
  await back();assert.equal(await page.locator('#jb-date').inputValue(),'2026-12-29');
  await click('brief:settings');await check('settings');
  for(const path of ['disable','notify','exact','folder','backup','restore','news','prepare'])assert.equal(await page.locator('a[href="/brief/action/'+path+'"]').count(),1);
  await back();await click('brief:demo');await check('demo');
  assert.match(await text(),/模拟数据/);assert.equal(await page.locator('[data-do^="detail:"],.jb-source').count(),0);
  await back();await back();
  state.issues=[];state.enabled=false;state.backup={configured:false};
  await page.evaluate(()=>window.dispatchEvent(new Event('briefopen')));
  await page.locator('a[href="/brief/action/enable"]').waitFor();await check('initial');
  await click('brief:rules');await page.locator('.sheet.briefRules').waitFor();
  const rules=await page.locator('.sheet.briefRules').innerText();
  assert.match(rules,/最多加 4 分或减 6 分/);
  assert.match(rules,/减 5 分.*加 3 分/);
  assert.match(rules,/减 1 分.*加 1 分/);
  assert.doesNotMatch(rules,/最多加减 10 分/);
  await check('rules');
  await back();assert.match(await text(),/设置本地自动备份/);
  state.issues=[{date:today,mode:'trial',status:'missed',reason:'预定时段内未启动'}];
  await page.evaluate(()=>window.dispatchEvent(new Event('briefchange')));
  await page.getByText('预定时段内未启动').waitFor();
  assert.equal(await page.locator('.jb-name').count(),0);
  // Keep yesterday's screen in memory and tap yesterday's result after midnight.
  const nextDay='2026-12-31';
  await page.clock.setFixedTime(new Date(nextDay+'T00:01:00+08:00'));
  state.today=nextDay;
  state.issues=[issue];
  const notification=d=>page.evaluate(date=>window.dispatchEvent(
    new CustomEvent('briefopen',{detail:{date}})),d);
  await notification(today);
  await page.locator('.jb-name').waitFor();
  assert.equal(await page.locator('.jb-top h1').innerText(),'往期内参');
  assert.match(await text(),/2026-12-30/);
  await click('brief:audit');
  assert.equal(await page.locator('.jb-source').nth(1).getAttribute('href'),'/brief/action/source?date='+today+'&pick=0&index=1');
  await check('overnight');
  await notification(nextDay);
  await page.locator('a[href="/brief/action/enable"]').waitFor();
  assert.equal(await page.locator('.jb-top h1').innerText(),'金股内参');
  assert.equal(await page.locator('.jb-name').count(),0);
  assert.deepEqual(errors,[]);
});

// Measure the painted segment, including subpixel rounding, rather than its CSS variable.
async function checkRange(page,position,marker){
  const track=page.locator('.jb-track');
  assert.equal(await track.getAttribute('aria-label'),marker);
  assert.equal(await track.locator('b').innerText(),marker);
  const rail=await track.boundingBox(),fill=await track.locator('i').boundingBox();
  assert.ok(rail.width>0);
  assert.ok(Math.abs(fill.x+fill.width-(rail.x+rail.width*position))<0.5,
    '区间圆点应位于 '+position*100+'%');
  const label=await track.locator('b').boundingBox();
  assert.ok(label.x>=0 && label.x+label.width<=page.viewportSize().width,'区间标注不能超出屏幕');
}

for(const width of [360,412])test('内参 · '+width+' 像素、130% 字体、价格区间及空记录',options,async t=>{
  const {page,state,click,text,check}=await openPage(t,width);
  const refresh=()=>page.evaluate(()=>window.refreshBrief());
  const maxLoss=page.locator('.jb-stats>div').filter({hasText:'最多下跌'}).locator('b');
  await click('briefOpen');
  await refresh();
  await page.locator('.jb-name').waitFor();
  assert.equal(await page.evaluate(()=>window.innerWidth),width);
  assert.match(await text(),/最低 16\.80/);
  assert.match(await text(),/最高 19\.80/);
  assert.equal(await maxLoss.innerText(),'2.00%');
  await checkRange(page,0.6,'入选 18.60');
  await check('today-'+width);

  const headingSize=()=>page.locator('.jb-top h1').evaluate(el=>parseFloat(getComputedStyle(el).fontSize));
  const initial=await headingSize();
  await page.addStyleTag({content:'body{-webkit-text-size-adjust:130%!important}'});
  assert.ok(await headingSize()>=initial*1.29,'移动端文字应实际放大');
  await checkRange(page,0.6,'入选 18.60');
  await click('brief:audit');
  await check('sources-'+width+'-large');
  await click('brief:pick:1');
  assert.equal(await maxLoss.innerText(),'1.10%');
  await checkRange(page,1,'高于区间上限 · 22.00');
  await check('above-'+width+'-large');
  await click('brief:pick:0');
  const p=state.issues[0].picks[0];
  p.price=16;
  p.review.low=1.4;
  await refresh();
  assert.equal(await maxLoss.innerText(),'0.00%','全程高于入选价，最多下跌应为零');
  await checkRange(page,0,'低于区间下限 · 16.00');
  p.low=p.high=p.price=18.6;
  p.review.low=null;
  await refresh();
  assert.equal(await maxLoss.innerText(),'—','缺失最低价不能显示为零跌幅');
  await checkRange(page,0.5,'入选 18.60');
  assert.match(await text(),/最低 18\.60/);
  assert.match(await text(),/最高 18\.60/);
  await check('flat-'+width+'-large');
  p.price=19;
  await refresh();
  await checkRange(page,1,'高于区间上限 · 19.00');
  p.low=null;
  await refresh();
  assert.equal(await page.locator('.jb-track').count(),0);
  assert.match(await text(),/历史价格数据不足/);
  assert.doesNotMatch(await text(),/NaN|Infinity/);
  await click('brief:settings');
  await check('settings-'+width+'-large');
  await click('brief:today');

  state.issues=[{...issue,status:'empty',reason:'今日没有股票通过全部筛选条件。',eligible:0,
    unchecked:0,missing:0,vetoed:0,excluded:0,picks:[]},
    {date:'2026-12-29',mode:'trial',status:'timeout',reason:'筛选超时',picks:[]},
    {date:'2026-12-28',mode:'trial',status:'insufficient',reason:'资料未核实',picks:[]},
    {date:'2026-12-25',mode:'trial',status:'missed',reason:'错过时段',picks:[]}];
  state.summary={count:0,done:0,pending:0,tracking:0,up:0,avg:null,worst:null,hit:0,emptyDays:1,validDays:1,failedDays:3};
  await refresh();
  assert.equal(await page.locator('.jb-empty h2').innerText(),'今日无股票达标');
  assert.equal(await page.locator('.jb-name,.jb-track,.jb-picks,.jb-stats').count(),0);
  assert.doesNotMatch(await text(),/示例智造|数据不足|筛选超时/);
  await check('empty-'+width+'-large');
  await click('brief:archive');
  const summary=page.locator('.jb-card').first();
  assert.match(await summary.innerText(),/期末上涨占比\s*暂无样本/);
  assert.match(await summary.innerText(),/无达标股 \/ 有效筛选日\s*1 \/ 1 天/);
  assert.match(await summary.innerText(),/失败日[^0-9]*3 天/);
  assert.doesNotMatch(await summary.innerText(),/\d+\.?\d*%|NaN|Infinity/);
  assert.equal(await page.locator('.jb-item').count(),4);
  assert.match(await page.locator('.jb-item').first().innerText(),/无股票达标/);
  await check('summary-'+width+'-large');
  // Having recommendations does not imply a completed seven-session sample.
  state.issues=[{...issue,date:'2026-12-29',picks:[pick,{...issue.picks[1],review:{status:'pending',days:7}}]}];
  Object.assign(state.summary,{count:2,tracking:1,pending:1,emptyDays:0,failedDays:0});
  await refresh();
  assert.match(await summary.innerText(),/暂无样本/);
  assert.match(await summary.innerText(),/跟踪中 1 只/);
  assert.match(await summary.innerText(),/待核实 1 只/);
  assert.doesNotMatch(await summary.innerText(),/\d+\.?\d*%|NaN|Infinity/);
  state.issues=[];
  Object.assign(state.summary,{count:0,tracking:0,pending:0,validDays:0});
  await refresh();
  assert.match(await text(),/暂无往期记录/);
  assert.match(await summary.innerText(),/暂无样本/);
  assert.match(await summary.innerText(),/失败日[^0-9]*0 天/);
  assert.doesNotMatch(await summary.innerText(),/\d+\.?\d*%|NaN|Infinity/);
  await check('archive-'+width+'-large');
});
