// Identifiers, labels and presets mirror the desktop catalogue. The formulas
// below are transparent Android rules and do not call a desktop executable.
(function (root) {
  'use strict';
  const fields = [
    {"key":"pe","label":"市盈率 PE(TTM)","unit":"倍","group":"估值","digits":1,"desc":"总市值 / 近四个季度归母净利润，亏损股为负"},
    {"key":"pb","label":"市净率 PB","unit":"倍","group":"估值","digits":2,"desc":"总市值 / 最新报告期净资产"},
    {"key":"ps","label":"市销率 PS(TTM)","unit":"倍","group":"估值","digits":1,"desc":"总市值 / 近四个季度营业收入，适合利润波动大的行业"},
    {"key":"mktcap","label":"总市值","unit":"亿","group":"估值","digits":0,"desc":"总股本 × 最新价"},
    {"key":"roe","label":"ROE（报告期）","unit":"%","group":"质量","digits":1,"desc":"加权净资产收益率，三季报为前三季度累计值"},
    {"key":"gross","label":"毛利率","unit":"%","group":"质量","digits":1,"desc":"（营收 - 营业成本）/ 营收，金融类公司不适用"},
    {"key":"cash","label":"净利现金含量","unit":"倍","group":"质量","digits":2,"desc":"每股经营现金流 / 每股收益，越高利润越有现金支撑"},
    {"key":"rev_yoy","label":"营收同比","unit":"%","group":"成长","digits":1,"desc":"最新报告期营业总收入同比增速"},
    {"key":"np_yoy","label":"净利同比","unit":"%","group":"成长","digits":1,"desc":"最新报告期归母净利润同比增速"},
    {"key":"pcf","label":"市现率 PCF(TTM)","unit":"倍","group":"现金回报","digits":1,"desc":"总市值 / 近四个季度经营现金流净额，越低代表现金回报越便宜"},
    {"key":"div","label":"股息率","unit":"%","group":"现金回报","digits":2,"desc":"最近一期公告口径，仅部分公司披露"},
    {"key":"chg","label":"今日涨跌幅","unit":"%","group":"交易","digits":2,"desc":"实时行情"},
    {"key":"turnover","label":"换手率","unit":"%","group":"交易","digits":2,"desc":"实时行情"},
    {"key":"amount","label":"成交额","unit":"亿","group":"交易","digits":2,"desc":"实时行情"}
  ];
  const dims = [
    {"key":"value","label":"估值","desc":"低 PE、低 PB、低 PS 得分更高","metrics":[["pe",true],["pb",true],["ps",true]]},
    {"key":"quality","label":"质量","desc":"高 ROE、高毛利率、高现金含量得分更高","metrics":[["roe",false],["gross",false],["cash",false]]},
    {"key":"growth","label":"成长","desc":"营收与净利增速越高得分越高","metrics":[["rev_yoy",false],["np_yoy",false]]},
    {"key":"cashflow","label":"现金回报","desc":"市现率越低、股息率越高得分越高","metrics":[["pcf",true],["div",false]]}
  ];
  const presets = [
    {"id":"bluechip","name":"低估值蓝筹","desc":"PE ≤ 15、PB ≤ 2、市值 ≥ 300 亿、ROE ≥ 8%，偏重估值与质量","filters":{"pe":[0,15],"pb":[0,2],"mktcap":[300,null],"roe":[8,null]},"weights":{"value":45,"quality":30,"growth":10,"cashflow":15}},
    {"id":"quality_growth","name":"质量成长","desc":"ROE ≥ 12%、毛利率 ≥ 25%、营收增速 ≥ 10%、净利增速 ≥ 15%、PE ≤ 40","filters":{"roe":[12,null],"gross":[25,null],"rev_yoy":[10,null],"np_yoy":[15,null],"pe":[0,40]},"weights":{"value":15,"quality":35,"growth":40,"cashflow":10}},
    {"id":"cash_cow","name":"现金奶牛","desc":"净利现金含量 ≥ 1、ROE ≥ 10%、净利增速 ≥ 0、PE ≤ 25，偏重盈利质量与现金回报","filters":{"cash":[1,null],"roe":[10,null],"np_yoy":[0,null],"pe":[0,25]},"weights":{"value":25,"quality":40,"growth":15,"cashflow":20}},
    {"id":"high_div","name":"低估值高股息","desc":"股息率 ≥ 2%、PE ≤ 20、PB ≤ 3、ROE ≥ 8%；股息率取公告口径，覆盖公司有限","filters":{"div":[2,null],"pe":[0,20],"pb":[0,3],"roe":[8,null]},"weights":{"value":30,"quality":20,"growth":5,"cashflow":45}}
  ];
  const groups = [
    {"group":"基本面策略","items":[{"key":"big_cap","name":"行业高增长"},{"key":"pb_roe","name":"高盈利价值"},{"key":"high_dividend","name":"高股息"},{"key":"food_beverage","name":"低估食品饮料"},{"key":"household_appliances","name":"优质家电"},{"key":"profit_preannounce","name":"业绩预增"}]},
    {"group":"大师策略","items":[{"key":"buffet","name":"价值龙头"},{"key":"trinity","name":"三一投资型风格选股法"},{"key":"davis","name":"估值业绩齐飞"},{"key":"derryman","name":"逆向投资"},{"key":"graham","name":"格雷厄姆型风格策略"},{"key":"fisher","name":"费雪型风格策略"}]},
    {"group":"综合策略","items":[{"key":"golden_strategy","name":"策略金股"},{"key":"increase_holding","name":"高管增持"},{"key":"investor_investigation","name":"机构调研"}]},
    {"group":"技术面-K线形态","items":[{"key":"dawn_breaks","name":"曙光初现"},{"key":"up_down_up","name":"两阳夹一阴（多方炮）"},{"key":"long_red_show_road","name":"长阳指路"},{"key":"xianrenzhilu","name":"仙人指路"},{"key":"morning_star","name":"早晨之星"},{"key":"red_three_solider","name":"红三兵"},{"key":"zthmq","name":"涨停回马枪"},{"key":"hibiscus_out_of_water","name":"出水芙蓉"},{"key":"over_drop_rebound","name":"超跌反弹"},{"key":"rise_big_up","name":"跳空向上"},{"key":"open_high_close_low","name":"高开低走"}]},
    {"group":"技术面-指标信号","items":[{"key":"macd_golden","name":"MACD金叉"},{"key":"macd_red_wave","name":"MACD红波"},{"key":"macd_bottom_deviate","name":"MACD底背离"},{"key":"kdj_golden","name":"KDJ金叉"},{"key":"kdj_super_golden","name":"黄金KDJ"},{"key":"kdj_bottom_deviate","name":"KDJ底背离"},{"key":"rsi_golden","name":"RSI金叉"},{"key":"rsi_oversold","name":"RSI超卖"},{"key":"rsi_bottom_deviate","name":"RSI底背离"},{"key":"bias_golden","name":"BIAS金叉"},{"key":"bias_oversold","name":"BIAS超卖"},{"key":"bias_bottom_deviate","name":"BIAS底背离"},{"key":"wr_oversold","name":"WR超卖"},{"key":"sar_buy_signal","name":"SAR买入信号"}]},
    {"group":"技术面-均线/布林","items":[{"key":"one_rise_three_ma","name":"一阳三线"},{"key":"ma_long","name":"均线多头发散"},{"key":"ma_long_boll_bt_mid","name":"均线多头发散且布林带中轨突破"},{"key":"boll_bt_upper","name":"布林带上轨突破"},{"key":"boll_bt_mid","name":"布林带中轨突破"},{"key":"ma_stick","name":"均线粘连"}]},
    {"group":"资金面策略","items":[{"key":"major_force","name":"主力抢筹"},{"key":"institution_chasing","name":"机构接盘"},{"key":"abnormal_trade_at_dayend","name":"尾盘掘金"},{"key":"margin_trade","name":"融资追涨"}]},
    {"group":"技术面-新高新低","items":[{"key":"today_newhigh_in_month","name":"今日创月内新高"},{"key":"today_newhigh_in_halfyear","name":"今日创半年新高"},{"key":"today_newhigh_in_year","name":"今日创一年新高"},{"key":"today_newhigh_in_hist","name":"今日创历史新高"},{"key":"today_newlow_in_month","name":"今日创月内新低"},{"key":"today_newlow_in_halfyear","name":"今日创半年新低"},{"key":"today_newlow_in_year","name":"今日创一年新低"},{"key":"today_newlow_in_hist","name":"今日创历史新低"}]},
    {"group":"技术面-均线突破","items":[{"key":"today_upbreak_ma5","name":"今日向上突破5日均线"},{"key":"today_upbreak_ma10","name":"今日向上突破10日均线"},{"key":"today_upbreak_ma20","name":"今日向上突破20日均线"},{"key":"today_upbreak_ma60","name":"今日向上突破60日均线"},{"key":"today_upbreak_ma120","name":"今日向上突破120日均线"},{"key":"today_upbreak_ma250","name":"今日向上突破250日均线"},{"key":"today_dnbreak_ma5","name":"今日向下突破5日均线"},{"key":"today_dnbreak_ma10","name":"今日向下突破10日均线"},{"key":"today_dnbreak_ma20","name":"今日向下突破20日均线"},{"key":"today_dnbreak_ma60","name":"今日向下突破60日均线"},{"key":"today_dnbreak_ma120","name":"今日向下突破120日均线"},{"key":"today_dnbreak_ma250","name":"今日向下突破250日均线"}]},
    {"group":"技术面-布林带","items":[{"key":"today_boll_upbreak_upper","name":"今日布林带向上突破上轨"},{"key":"today_boll_upbreak_mid","name":"今日布林带向上突破中轨"},{"key":"today_boll_upbreak_lower","name":"今日布林带向上突破下轨"},{"key":"today_boll_dnbreak_upper","name":"今日布林带向下突破上轨"},{"key":"today_boll_dnbreak_mid","name":"今日布林带向下突破中轨"},{"key":"today_boll_dnbreak_lower","name":"今日布林带向下突破下轨"}]},
    {"group":"技术面-MACD","items":[{"key":"today_macd_green_to_red","name":"今日MACD绿转红"},{"key":"today_macd_red_expanding","name":"今日MACD红柱扩大"},{"key":"today_macd_red_knee","name":"今日MACD红柱拐点确认"},{"key":"today_macd_red_shrink","name":"今日MACD红柱收缩"},{"key":"today_macd_red_to_green","name":"今日MACD红转绿"},{"key":"today_macd_green_expanding","name":"今日MACD绿柱扩大"},{"key":"today_macd_green_knee","name":"今日MACD绿柱拐点确认"},{"key":"today_macd_green_shrink","name":"今日MACD绿柱收缩"},{"key":"today_macd_golden_cross","name":"今日MACD金叉"},{"key":"today_macd_dead_cross","name":"今日MACD死叉"}]},
    {"group":"技术面-涨跌统计","items":[{"key":"today_continue_up","name":"今日连涨"},{"key":"today_continue_down","name":"今日连跌"}]},
    {"group":"技术面-涨跌停","items":[{"key":"today_first_limitup","name":"今日首板涨停"},{"key":"today_first_limitdown","name":"今日首板跌停"},{"key":"today_continue_limitup","name":"今日连板涨停"},{"key":"today_continue_limitdown","name":"今日连板跌停"}]},
    {"group":"技术面-成交量","items":[{"key":"today_volume_expanding_s","name":"短期放量"},{"key":"today_volume_expanding_m","name":"中期放量"},{"key":"today_volume_expanding_l","name":"长期放量"},{"key":"today_volume_shrinking_s","name":"短期缩量"},{"key":"today_volume_shrinking_m","name":"中期缩量"},{"key":"today_volume_shrinking_l","name":"长期缩量"}]}
  ];

  const byKey = Object.create(null), tech = new Set();
  for (const group of groups) {
    for (const item of group.items) {
      byKey[item.key] = item.name;
      if (group.group.startsWith('技术面')) tech.add(item.key);
    }
  }
  const eventsSet = new Set(['increase_holding','investor_investigation','major_force',
    'institution_chasing','abnormal_trade_at_dayend','margin_trade']);
  const extrema = new Map([['today_newhigh_in_hist','high'],['today_newlow_in_hist','low']]);
  function extremeDate(extreme) {
    const date = extreme && extreme.date;
    if (typeof date!=='string' || !/^\d{4}-\d{2}-\d{2}$/.test(date)) return '';
    const day = new Date(date+'T00:00:00Z');
    return Number.isFinite(day.getTime()) && day.toISOString().slice(0,10)===date ? date.replace(/-/g,'') : '';
  }
  const fieldsSet = new Set(fields.map(field=>field.key));
  const finite = Number.isFinite;
  const num = v => finite(v) ? v : null;
  const pos = v => finite(v) && v > 0;
  const min = (v,n) => finite(v) && v >= n;
  const max = (v,n) => finite(v) && v <= n;
  const cheap = (v,n) => pos(v) && v <= n;
  const one = v => Math.round(v*10)/10;
  const safeDiv = (v,d) => finite(v) && finite(d) && d !== 0 ? num(v/d) : null;
  const isST = name => /ST|退/i.test((name || '').replace(/\s/g,''));
  const boardOf = id => /^(sh60|sz00)\d{4}$/.test(id) ? 'main' :
    /^sh68\d{4}$/.test(id) ? 'star' : /^sz30\d{4}$/.test(id) ? 'growth' : '';

  function metrics(q,f) {
    const cap = pos(q.cap) ? q.cap : null;
    const capYuan = cap === null ? null : cap*1e8;
    return {
      pe:num(q.pe),pb:num(q.pb),ps:safeDiv(capYuan,f.salesTTM),mktcap:cap,
      roe:num(f.roe),gross:num(f.gross),cash:num(f.cash),rev_yoy:num(f.rev),np_yoy:num(f.profit),
      pcf:safeDiv(capYuan,f.flowTTM),div:min(f.dividend,0) ? num(f.dividend*100/q.price) : null,
      chg:num(q.pct),turnover:num(q.turnover),amount:min(q.amount,0) ? q.amount/1e8 : null
    };
  }

  // Scores use all fresh A-share prices as a fixed reference, before filtering.
  // Each exact tie receives the average of the tied percentile positions.
  function scoreColumns(rows,weights) {
    const values = dims.map(dim=>weights ? (pos(weights[dim.key]) ? weights[dim.key] : 0) : 1);
    for (let i=0; i<dims.length; ++i) {
      const dim = dims[i];
      for (const [key,invert] of dim.metrics) {
        const valid = [];
        for (const row of rows) {
          const v = row.metrics[key];
          if (!finite(v)) continue;
          row.n++;
          // Nonpositive multiples do not qualify as cheap. A positive cash
          // ratio on a loss can also result from two negatives.
          if ((invert && v <= 0) || (key==='cash' && v > 0 && max(row.metrics.roe,0))) continue;
          row.temp = v;
          valid.push(row);
        }
        valid.sort((a,b)=>a.temp-b.temp);
        for (let a=0,b; a<valid.length; a=b) {
          b = a+1;
          while (b<valid.length && valid[b].temp === valid[a].temp) b++;
          const rank = valid.length === 1 ? 50 : 50*(a+b-1)/(valid.length-1);
          for (let j=a; j<b; ++j) valid[j].sum += invert ? 100-rank : rank;
        }
      }
      for (const row of rows) {
        const points = row.n ? row.sum/row.n : null;
        row.dims[dim.key] = points === null ? null : one(points);
        if (points !== null) {
          row.weighted += points*values[i];
          row.used += values[i];
        }
        row.sum = row.n = 0;
      }
    }
    for (const row of rows) row.score = row.used ? one(row.weighted/row.used) : null;
  }
  function median(nums) {
    nums.sort((a,b)=>a-b);
    const j = Math.floor(nums.length/2);
    return nums.length%2 ? nums[j] : (nums[j-1]+nums[j])/2;
  }
  function relativeGrowth(rows) {
    const industries = new Map();
    for (const row of rows) {
      const {rev_yoy:rev,np_yoy:profit} = row.metrics;
      const name = row.f.industry;
      if (!name || !finite(rev) || !finite(profit)) continue;
      if (!industries.has(name)) industries.set(name,{rev:[],profit:[]});
      const industry = industries.get(name);
      industry.rev.push(rev);
      industry.profit.push(profit);
    }
    for (const [key,d] of industries) {
      if (d.rev.length < 3) industries.delete(key);
      else industries.set(key,{rev:median(d.rev),profit:median(d.profit)});
    }
    return industries;
  }

  // Keep a rule and its user-visible definition together.
  const custom = Object.create(null);
  function add(key,text,test) {
    custom[key] = {text,test};
  }
  add('big_cap','营收同比至少 10%，净利同比至少 15%，两项均高于本行业中位数。同行至少有 3 家具备两项数据。',(m,r,industries)=>{
    const d = industries.get(r.f.industry);
    return d && min(m.rev_yoy,10) && min(m.np_yoy,15) && m.rev_yoy>d.rev && m.np_yoy>d.profit;
  });
  add('pb_roe','市净率大于 0 且不超 3 倍，报告期 ROE 至少 12%，市盈率大于 0 且不超 25 倍。',m=>
    cheap(m.pb,3) && min(m.roe,12) && cheap(m.pe,25));
  add('high_dividend','最近一次公告的每股现金分红除以最新股价，股息率至少 3%。缺少公告不计。',m=>min(m.div,3));
  add('food_beverage','酒类、饮料乳品、休闲食品、食品加工或调味发酵品行业，市盈率大于 0 且不超 20 倍，报告期 ROE 至少 8%。',(m,r)=>
    /^(白酒|非白酒|饮料乳品|休闲食品|食品加工|调味发酵品|食品饮料)/.test(r.f.industry) && cheap(m.pe,20) && min(m.roe,8));
  add('household_appliances','家电、家电零部件或厨卫电器行业，报告期 ROE 至少 10%，毛利率至少 20%，净利同比非负。',(m,r)=>
    /家电|家用电器|厨卫电器/.test(r.f.industry) && min(m.roe,10) && min(m.gross,20) && min(m.np_yoy,0));
  add('profit_preannounce','已披露的业绩预告中，预计归母净利润同比增幅下限大于 0。仅看预告快照，不代表最终业绩。',(m,r)=>pos(r.f.forecast));
  const style = '本地风格筛选 · ';
  add('buffet','总市值至少 300 亿元，报告期 ROE 至少 12%，净利现金含量至少 1 倍，市盈率大于 0 且不超 25 倍。',m=>
    min(m.mktcap,300) && min(m.roe,12) && min(m.cash,1) && cheap(m.pe,25));
  add('trinity','市盈率大于 0 且不超 20 倍，报告期 ROE 至少 10%，营收同比和净利同比均至少 10%。',m=>
    cheap(m.pe,20) && min(m.roe,10) && min(m.rev_yoy,10) && min(m.np_yoy,10));
  add('davis','净利同比至少 20%，营收同比为正，市盈率大于 0 且不高于净利增速的百分数，今天股价上涨。',m=>
    min(m.np_yoy,20) && pos(m.rev_yoy) && cheap(m.pe,m.np_yoy) && pos(m.chg));
  add('derryman','市盈率大于 0 且不超 12 倍，市净率大于 0 且不超 1.5 倍，报告期 ROE 为正，今天股价下跌。',m=>
    cheap(m.pe,12) && cheap(m.pb,1.5) && pos(m.roe) && finite(m.chg) && m.chg<0);
  add('graham','市盈率大于 0 且不超 15 倍，市净率为正，两者乘积不超 22.5，报告期 ROE 为正。',m=>
    cheap(m.pe,15) && pos(m.pb) && m.pe*m.pb<=22.5 && pos(m.roe));
  add('fisher','营收和净利同比均至少 15%，毛利率至少 30%，报告期 ROE 至少 10%。',m=>
    min(m.rev_yoy,15) && min(m.np_yoy,15) && min(m.gross,30) && min(m.roe,10));
  add('golden_strategy','四维分数各至少 50，四维等权平均至少 70，市盈率及报告期 ROE 为正。此条件固定，最终排序使用所选权重。',(m,r)=>
    pos(m.pe) && pos(m.roe) && dims.every(d=>min(r.dims[d.key],50)) && dims.reduce((a,d)=>a+r.dims[d.key],0)>=280);
  const styles = new Set(groups.find(g=>g.group==='大师策略').items.map(i=>i.key));
  function describe(key,events,extreme) {
    if (extrema.has(key)) {
      const field = extrema.get(key);
      if (!extremeDate(extreme) || !Array.isArray(extreme[field])) return '缺少历史极值名单，当前不可用。';
      const label = field==='high' ? '历史新高' : '历史新低';
      return (extreme.source || '历史极值快照')+' · '+extreme.date+' · '+label+'名单 '+
        new Set(extreme[field]).size+' 只。'+(extreme.rule || '')+'仅匹配与名单同一交易日的行情。';
    }
    if (tech.has(key)) return root.Technical ? '本地技术规则 · '+root.Technical.describe(key) : '技术规则未加载。';
    if (custom[key]) return (styles.has(key) ? style : '本地规则 · ')+custom[key].text;
    if (eventsSet.has(key)) {
      const text = events && events.rules && events.rules[key];
      const date = events && events.dates && events.dates[key];
      if (!text || (events.errors && events.errors[key])) return '该事件快照暂不可用。';
      return '事件快照'+(date?' · '+date:'')+' · '+text;
    }
    return '';
  }

  function inBounds(m,filters) {
    for (const [key,range] of filters) {
      if (!fieldsSet.has(key) || !Array.isArray(range)) return false;
      const [lo,hi] = range;
      const v = m[key];
      if (lo!=null && (!finite(lo) || !min(v,lo))) return false;
      if (hi!=null && (!finite(hi) || !max(v,hi))) return false;
    }
    return true;
  }
  function reasons(row,weights,events) {
    const out = [];
    const first = row.hits[0];
    if (first) out.push('命中'+byKey[first]+(row.hits.length>1?'等 '+row.hits.length+' 项':''));
    if (eventsSet.has(first) && events.units && events.units[first]) {
      const amount = events.data[row.id][first];
      const unit = events.units[first];
      const pretty = amount>=1e8 ? one(amount/1e8)+' 亿' : amount>=1e4 ? one(amount/1e4)+' 万' : one(amount)+' ';
      out.push('快照记录 '+pretty+unit);
    }
    if (first==='profit_preannounce') out.push('预增下限 '+row.f.forecast+'%');
    const weight = d=>weights ? weights[d.key] || 0 : 1;
    const ranked = dims.filter(d=>finite(row.dims[d.key])).sort((a,b)=>row.dims[b.key]*weight(b)-row.dims[a.key]*weight(a));
    const labels = {pe:'市盈率',pb:'市净率',ps:'市销率',roe:'ROE',gross:'毛利率',cash:'净利现金含量',
      rev_yoy:'营收同比',np_yoy:'净利同比',pcf:'市现率',div:'股息率',chg:'涨跌幅',turnover:'换手率',amount:'成交额'};
    const multiples = new Set(['pe','pb','ps','cash','pcf']);
    function push(key) {
      const v = row.metrics[key];
      if (finite(v)) out.push(labels[key]+' '+Number(v.toFixed(2))+(multiples.has(key)?' 倍':key==='amount'?' 亿元':'%'));
    }
    if (first==='high_dividend') push('div');
    for (const d of ranked) {
      for (const [key] of d.metrics) {
        if (first==='high_dividend' && key==='div') continue;
        if (finite(row.metrics[key])) { push(key); break; }
      }
    }
    for (const key of ['chg','amount','turnover']) push(key);
    if (out.length<3) out.push('最新价 '+row.q.price+' 元');
    while (out.length<3) out.push(out.length===1?'部分财务指标缺失':'缺少更多可比数据');
    return out.slice(0,3);
  }
  function risk(row) {
    const m = row.metrics;
    if (isST(row.q.name)) return '带风险警示或退市标记，请核对最新交易所公告。';
    if (max(m.pe,0) || max(m.roe,0)) return '盈利指标非正，需核对亏损及净资产状况。';
    if (Math.abs(m.chg)>=7) return '当日价格变化较大，盘中信号可能迅速反转。';
    if (max(m.pcf,0)) return '经营现金流偏弱，需查看利润能否转化为现金。';
    if (max(m.np_yoy,-10)) return '净利同比下降至少 10%，需核实原因。';
    if (dims.some(d=>row.dims[d.key]===null)) return '部分维度缺失，分数仅按可用指标计算。';
    if (min(m.np_yoy,100)) return '净利增速较高，需核实上年基数及一次性收益。';
    if (min(m.pe,60)) return '估值较高，需核对未来盈利能否支撑股价。';
    if (row.hits.some(key=>eventsSet.has(key))) return '公告或交易事件存在时滞，请核实最新变化。';
    if (row.hits.some(key=>extrema.has(key))) return '历史极值名单为当日快照，盘中可能发生变化。';
    if (row.hits.some(key=>tech.has(key))) return '日线信号可能随盘中价格和成交量变化。';
    return '不同行业的指标差异较大，需结合最新财报判断。';
  }

  function run(quotes,config,factors,events,history,extreme) {
    config = config || {};
    const fin = factors && factors.data || {};
    const news = events && events.data || {};
    const keys = Array.from(new Set(Array.isArray(config.keys)?config.keys:[]));
    const technical = keys.filter(k=>tech.has(k) && !extrema.has(k));
    const asOf = extremeDate(extreme);
    const extremeLists = new Map();
    for (const key of keys) {
      if (!asOf || !extrema.has(key)) continue;
      const ids = extreme[extrema.get(key)];
      if (Array.isArray(ids)) extremeLists.set(key,new Set(ids));
    }
    const counts = {};
    for (const key of keys) Object.defineProperty(counts,key,{value:0,writable:true,enumerable:true});
    const filters = Object.entries(config.filters || {});
    const board = config.board || 'all';
    const rows = [], seen = new Map();
    let coverage = 0;
    for (const q of Array.isArray(quotes)?quotes:[]) {
      if (!q || !boardOf(q.id) || !pos(q.price)) continue;
      const prior = seen.get(q.id);
      if (!prior || q.time>prior.time) seen.set(q.id,q);
    }
    for (const q of seen.values()) {
      const f = fin[q.id] || {};
      rows.push({id:q.id,q,f,metrics:metrics(q,f),dims:{},sum:0,n:0,temp:0,weighted:0,used:0});
    }
    scoreColumns(rows,config.weights);
    const industries = keys.includes('big_cap') ? relativeGrowth(rows) : null;
    const matches = [];
    for (const row of rows) {
      if (board!=='all' && boardOf(row.id)!==board) continue;
      if (config.excludeST!==false && isST(row.q.name)) continue;
      if (!inBounds(row.metrics,filters)) continue;
      // Series.current decodes a stock's history lazily. Consume each array
      // immediately so a full-market scan never retains thousands of series.
      let signals;
      if (technical.length && history && root.Technical) {
        const bars = history[row.id];
        if (bars instanceof Float64Array && bars.length>=2) {
          coverage++;
          signals = root.Technical.matchMacd(bars,technical);
        } else if (Array.isArray(bars) && bars.length>=2 && Array.isArray(bars[bars.length-1]) &&
            pos(bars[bars.length-1][2])) {
          coverage++;
          signals = root.Technical.match(bars,technical,row.id,row.q.name);
        }
      }
      row.hits = [];
      for (const key of keys) {
        let hit = false;
        if (extrema.has(key)) {
          const time = row.q.time;
          hit = extremeLists.has(key) && typeof time==='string' && /^\d{8}(?:[01]\d|2[0-3])[0-5]\d[0-5]\d$/.test(time) &&
            time.slice(0,8)===asOf && extremeLists.get(key).has(row.id);
        } else if (tech.has(key)) hit = signals && signals.includes(key);
        else if (custom[key]) hit = custom[key].test(row.metrics,row,industries);
        else if (eventsSet.has(key)) hit = news[row.id] && pos(news[row.id][key]) &&
          !(events.errors && events.errors[key]);
        if (hit) {
          row.hits.push(key);
          counts[key]++;
        }
      }
      if (!keys.length || (config.op==='OR' ? row.hits.length>0 : row.hits.length===keys.length)) matches.push(row);
    }
    // Only truncate after computing each full hit set and their intersection or union.
    matches.sort((a,b)=>(b.score===null?-1:b.score)-(a.score===null?-1:a.score) ||
      (b.metrics.amount||0)-(a.metrics.amount||0) || a.id.localeCompare(b.id));
    const picks = matches.slice(0,10).map(row=>({
      id:row.id,score:row.score,reasons:reasons(row,config.weights,events),risk:risk(row),metrics:row.metrics,dims:row.dims,hits:row.hits
    }));
    return {picks,count:matches.length,coverage,counts};
  }
  root.Strategy = Object.freeze({fields,dims,presets,groups,describe,run});
})(typeof globalThis !== 'undefined' ? globalThis : self);
