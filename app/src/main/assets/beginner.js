// Independent of the strategy builder. All percentages below use percentage points.
(function(root) {
  'use strict';
  const finite=Number.isFinite;
  const scale=(x,cap)=>Math.max(0,Math.min(1,x/cap));
  function board(id) {
    if (id.startsWith('sh68')) return '科创板';
    if (id.startsWith('sz30')) return '创业板';
    if (id.startsWith('sh60')) return '沪市主板';
    if (id.startsWith('sz00')) return '深市主板';
    if (id.startsWith('bj')) return '北交所';
    return '';
  }
  function trend(closes) {
    if (!closes || closes.length<121) return null;
    const n=closes.length;
    let peak=0,drawdown=0,sum20=0,sum60=0;
    for (let i=n-121;i<n;i++) {
      const price=closes[i];
      if (!finite(price) || price<=0) return null;
      peak=Math.max(peak,price);
      drawdown=Math.max(drawdown,(peak-price)/peak*100);
      if (i>=n-60) sum60+=price;
      if (i>=n-20) sum20+=price;
    }
    const last=closes[n-1];
    // Ignore tiny rounding differences when a prior close was rebased on an ex-date.
    let streak=0;
    for(let i=n-1;i>0;i--) {
      const prev=closes[i-1];
      if(!finite(prev)||prev<=0||closes[i]-prev<=Number.EPSILON*closes[i]*4)break;
      streak++;
    }
    return {drawdown,ma20:sum20/20,ma60:sum60/60,streak,
      mtd:closes.mtd??null,ytd:closes.ytd??null,
      r20:(last/closes[n-21]-1)*100,r60:(last/closes[n-61]-1)*100};
  }
  // Keep cheap filters and the final pass identical. In particular a first-day
  // listing has no previous bars and must never gate the rest of the screen.
  function candidate(q,f) {
    if (!f || !f.industry || !q.name || /ST|退|停牌|^[NC]/i.test(q.name.replace(/\s/g,''))) return false;
    return [q.price,q.amount,q.pe,q.pct,f.rev,f.profit,f.roe,f.flowTTM].every(finite) &&
      q.amount>=1e8 && q.pe>0 && q.pe<=80 && q.pct<9.5 &&
      f.rev>=10 && f.profit>=15 && f.roe>0 && f.flowTTM>0;
  }
  function screen(quotes,factors,history) {
    const qualified=[];
    let covered=0;
    for (const q of quotes) {
      const f=factors.data[q.id];
      if (!candidate(q,f)) continue;
      const closes=history[q.id], t=trend(closes);
      if (!t || closes[closes.length-1]!==q.price) continue;
      covered++;
      if (t.drawdown>50 || t.r60<=0 || t.r60>80 || t.r20>30 ||
          !(q.price>t.ma20 && t.ma20>t.ma60)) continue;
      // Cap growth and momentum contributions so outliers cannot dominate.
      const score=20*scale(f.rev,40)+20*scale(f.profit,60)
        +20*scale(t.r60,40)+15*scale(t.r20,15)
        +15*(1-t.drawdown/50)+10*(1-q.pe/80);
      qualified.push({id:q.id,board:board(q.id),industry:f.industry,rev:f.rev,profit:f.profit,
        pe:q.pe,score,amount:q.amount,...t});
    }
    qualified.sort((a,b)=>b.score-a.score || b.amount-a.amount || a.id.localeCompare(b.id));
    return {picks:qualified,count:qualified.length,covered};
  }
  function list(picks,market,order) {
    const result=picks.filter(p=>!market||p.board===market);
    if (['mtd','ytd','streak','flow'].includes(order)) {
      result.sort((a,b)=>{
        const x=a[order],y=b[order];
        if (!finite(x)||!finite(y)) return Number(finite(y))-Number(finite(x));
        return y-x;
      });
    }
    return result;
  }
  function horizon(date) {
    const d=new Date(date+'T00:00:00Z');
    const last=new Date(Date.UTC(d.getUTCFullYear(),d.getUTCMonth()+7,0));
    last.setUTCDate(Math.min(last.getUTCDate(),d.getUTCDate()));
    return last.toISOString().slice(0,10);
  }
  root.Beginner=Object.freeze({candidate,trend,screen,list,horizon});
})(globalThis);
