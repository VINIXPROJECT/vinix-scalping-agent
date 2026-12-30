/* The Commodity screen: four futures, paper trades only. It reads and shows; the buttons only pause new paper trades, confirm a report and start the history test. */
(()=>{'use strict';
 const el=(t,c,...k)=>{const e=document.createElement(t);if(c)e.className=c;for(const x of k)if(x!=null)e.append(x);return e};
 const svg=(t,a,...k)=>{const e=document.createElementNS('http://www.w3.org/2000/svg',t);for(const n in a)e.setAttribute(n,a[n]);e.append(...k);return e};
 const under=(v,...l)=>el('span','cmwhat',v,...l.filter(Boolean).map(x=>el('small',null,x)));
 const what=t=>el('span','cmwhat',el('b',null,t.name),t.contract?el('small',null,t.contract):null,t.quantity?el('small',null,`${t.side>0?'Bought':'Sold'} ${t.quantity}`):null);
 const API='/api/v1/commodity',NA='Not known',IST={timeZone:'Asia/Kolkata'};
 const fill=(b,...k)=>b.replaceChildren(...k.filter(x=>x!=null));
 const get=async(u,o)=>{try{const r=await fetch(u,{cache:'no-store',...o});return r.ok?await r.json():null}catch(e){return null}};
 const hm=t=>t?new Date(t).toLocaleTimeString('en-IN',{...IST,hour:'2-digit',minute:'2-digit',hour12:false}):NA;
 const dm=t=>new Date(t).toLocaleDateString('en-IN',{...IST,day:'numeric',month:'short'}),day=t=>new Date(t).toLocaleDateString('en-CA',IST);
 const when=t=>!t?NA:day(t)===day(Date.now())?hm(t):dm(t)+' '+hm(t),weekday=t=>new Date(t).toLocaleDateString('en-IN',{...IST,weekday:'short',day:'numeric',month:'short'})+', '+hm(t);
 const px=v=>v==null||!isFinite(v)?NA:Number(v).toLocaleString('en-IN',{minimumFractionDigits:v<1000?2:0,maximumFractionDigits:v<1000?2:1});
 const inr=v=>v==null?NA:(Math.round(v)<0?'−₹':'₹')+Math.abs(Math.round(v)).toLocaleString('en-IN'),plus=v=>v==null?NA:(Math.round(v)>0?'+':'')+inr(v);
 const pct=(v,d=1)=>v==null?NA:(v>0?'+':v<0?'−':'')+Math.abs(v).toFixed(d)+'%',big=v=>v==null?NA:Number(v).toLocaleString('en-IN',{maximumFractionDigits:0});
 const tone=v=>v==null||Math.round(v)===0?'':v>0?'good':'bad',times=v=>v==null?NA:(v>0?'+':v<0?'−':'')+Math.abs(v).toFixed(1)+' times the risk';
 const badge=(t,c)=>el('span','cmbadge '+(c||''),t),fact=(k,v,c)=>el('div',null,el('dt',null,k),el('dd',c||null,v));
 const same=(()=>{const m={};return(k,v)=>{const s=JSON.stringify(v);if(m[k]===s)return true;m[k]=s;return false}})();
 const button=(t,f,c)=>{const b=el('button',c||null,t);b.type='button';b.onclick=f;return b};
 const table=(heads,rows,label)=>{const t=el('table'),h=el('tr'),b=el('tbody');heads.forEach(x=>{const c=el('th',null,x);c.scope='col';h.append(c)});for(const r of rows){if(r instanceof Node){b.append(r);continue}const tr=el('tr');r.forEach(c=>tr.append(c instanceof HTMLTableCellElement?c:el('td',null,c)));b.append(tr)}t.append(el('thead',null,h),b);const w=el('div','cmscroll',t);w.tabIndex=0;w.setAttribute('role','region');w.setAttribute('aria-label',label);return w};

 let D=null,C=null,sel='NATGAS',side='',on=false,timer=0,beat=0,lost=false;try{sel=localStorage.getItem('vx-commodity')||sel}catch(e){}
 const card=()=>D&&(D.cards.find(c=>c.id===sel)||D.cards[0]);

 /* ---------- live ---------- */
 const live=el('div','cm'),head=el('section','panel cmhead'),pauses=el('div','cmpauses'),tiles=el('div','cmtiles'),mid=el('div','cmmid'),chartBox=el('section','panel cmchartbox'),right=el('section','panel cmside'),below=el('section','panel cmbelow');
 pauses.setAttribute('aria-live','polite');tiles.setAttribute('role','group');tiles.setAttribute('aria-label','Choose a commodity');mid.append(chartBox,right);live.append(head,pauses,tiles,mid,below);
 const wait=el('p','cmnote','Loading');head.append(wait);
 const providerBox=el('section','panel cmhead');providerBox.dataset.providerMarket='commodity';live.insertBefore(providerBox,head);
 const providerResults=el('section','panel cmbelow');live.insertBefore(providerResults,below);
 function paintProvider(){const p=D.providerResearch||{},rows=p.daily||[];if(same('provider-results',[D.claude,p]))return;
  providerResults.replaceChildren(el('h2',null,'Commodity provider evidence'),el('p','cmnote',p.note||'Independent Claude research is excluded from the main desk.'),
    table(['Provider','Verified trades','Open','Net','Win %','Net R/trade','PF','Drawdown'],rows.map(x=>[x.provider,x.verified,x.open,plus(x.net),pct(x.winRate),x.expectancy==null?NA:Number(x.expectancy).toFixed(2),x.profitFactor==null?NA:Number(x.profitFactor).toFixed(2),inr(x.drawdown)]),'Provider performance'),
    table(['Opportunity','Own fill','Claude research fill','Own net','Claude net','Difference'],(p.pairs||[]).map(x=>[x.opportunity,x.own||NA,x.claude||NA,plus(x.ownNet),plus(x.claudeNet),plus(x.difference)]),'Common snapshot comparisons'),
    el('h3',null,'Claude decisions and execution reasons'),table(['Commodity','Provider','State','Latency (ms)','Strategy','Reason','Bullish evidence','Bearish evidence','Missing evidence','Regime','Approved zone / stop / target','Exit advice (advisory)','Post-trade review','Legacy approval (advisory)'],((D.claude||[]).length?D.claude:p.decisions||[]).map(x=>[x.commodity,x.provider||'Claude',x.status||x.state,x.latencyMs??NA,x.decision?.strategy||NA,x.reason||NA,(x.decision?.bullish||[]).join('; '),(x.decision?.bearish||[]).join('; '),(x.decision?.missing||[]).join('; '),x.decision?.regime||NA,x.decision?.entryLow==null?NA:`${x.decision.entryLow}–${x.decision.entryHigh} / ${x.decision.stop} / ${x.decision.target}`,x.decision?.exitAdvice||NA,x.decision?.postTradeReview||NA,x.decision?.baselineApproval||NA]),'Claude decision audit'),
    el('h3',null,'Separate Claude paper research trades'),table(['ID','Commodity','Strategy','Entry','Stop','Target','State','Net'],(p.researchTrades||[]).map(x=>{const t=x.t;return[t.id,t.name,t.strategy,t.entry,t.stop,t.target,t.status,plus(t.netInr??x.liveNet)]}),'Claude research trades'));
 }


 function paintHead(){
  const d=D.day,state=!D.enabled?'The commodity module is switched off in the settings file':!D.paper?'New trades are stopped: the mode in the settings file is not "paper"':D.problem?D.problem:D.open?`MCX is open until ${hm(D.closes)}`:D.opens==null&&D.hoursConfirmed?'MCX is closed today':D.opens&&Date.parse(D.now)<Date.parse(D.opens)?`MCX opens at ${hm(D.opens)}`:'MCX is closed now';
  const P=D.portfolio||{},S=P.snapshot||{};
  if(same('head',[state,D.on,d,D.open,D.hoursConfirmed,D.global,lost,P,D.decider]))return;
  const sw=button(D.on?'Stop new trades':'Allow new trades',async()=>{sw.disabled=true;take(await get(API+(D.on?'/off':'/on'),{method:'POST'}))},D.on?'':'primary');
  head.replaceChildren(...[el('div','cmstate',el('h2',null,lost?'The app does not answer. These are the last known numbers.':state),el('p','cmnote','Paper trades only. This screen can never place a real order.'+(D.decider==='CLAUDE'?' Decisions: Claude selects from independently evaluated approved strategies; Java controls risk and exits.':' Decisions: your own agents (the rules).')+(D.on?'':' You stopped new trades; an open trade is still looked after.')+(D.open&&!D.hoursConfirmed?' Upstox did not confirm today’s hours, so the usual ones are used.':''))),
   el('dl','cmfacts',fact('Result today',plus(d.net),tone(d.net)),fact('Loss limit left (reserved included)',`${inr(S.dailyLeft??d.left)} of ${inr(d.limit)}`),fact('Trades today',`${d.trades} of ${d.maxTrades}`),fact('US open window',D.global.from?`${hm(D.global.from)} to ${hm(D.global.to)}${D.global.in?', now':''}`:D.global.text)),P.snapshot?el('dl','cmfacts',fact('Paper equity',inr(S.equity)),fact('Reserved risk',inr(S.reservedRisk)),fact('Unrealised loss',inr(S.unrealizedLoss)),fact('Free margin',inr(S.freeMargin)),fact('Drawdown',`${inr(S.drawdown)} / ${inr(P.drawdownLimit)}`)):null,P.snapshot&&(S.unknown||S.staleMarks||P.storageBlocked)?el('p','cmwarn','New entries blocked: '+[S.unknown?'unknown outcome':null,S.staleMarks?'stale marks':null,P.storageBlocked?'storage unavailable':null].filter(Boolean).join(', ')):null,...(P.cooldowns||[]).filter(x=>x.active).map(x=>el('p','cmwarn',`${x.commodity} ${x.side}: ${x.streak} consecutive losses; paused until ${hm(x.until)}`)),(P.lossesToday||[]).length?el('dl','cmfacts',...P.lossesToday.map(x=>fact(`${x.commodity}: losing trades today`,`${x.losses} of ${x.limit}${x.blocked?', no new entry until tomorrow':''}`,x.blocked?'bad':null))):null,sw].filter(x=>x!=null))}

 function paintPauses(){
  const l=D.inventory.filter(v=>!v.clear);if(same('pauses',l.map(v=>[v.type,v.state,v.text])))return;
  pauses.replaceChildren(...l.map(v=>{const names=D.cards.filter(c=>c.gates.some(g=>g.name==='Inventory report'&&g.text===v.text)).map(c=>c.name).join(', ')||(v.type==='gas'?'Natural Gas Mini':'Crude Oil');
   const b=v.state==='WAITING'?button('I have checked the report',async()=>{b.disabled=true;take(await get(API+'/report?type='+v.type,{method:'POST'}))}):null;
   return el('div','cmpause',el('div',null,el('b',null,names+': new trades are paused'),el('p',null,v.text)),b)}))}

 const mood=c=>{if(c.trade){const t=c.trade.t;return[(t.side>0?'Bought, ':'Sold, ')+plus(c.trade.liveNet),tone(c.trade.liveNet)]}
  const s=[c.buy,c.sell].filter(Boolean);if(s.some(x=>x.state==='REFUSED'))return['Signal not good enough','wait'];if(s.some(x=>x.state==='WAIT'))return[D.rules.cross?'Crossed, waiting to confirm':'Waiting for the retest','wait'];return[c.ema==null?'No signal yet':c.price>=c.ema?'Above the 50 EMA':'Below the 50 EMA','']};
 function paintTiles(){
  if(same('tiles',[sel,D.cards.map(c=>[c.price,c.changePct,mood(c),c.buildup&&c.buildup.kind,c.contract])]))return;
  const had=tiles.contains(document.activeElement);
  tiles.replaceChildren(...D.cards.map(c=>{const [m,t]=mood(c),b=button('',()=>choose(c.id),'cmtile');b.setAttribute('aria-pressed',String(c.id===sel));
   b.append(el('span','cmname',c.name),el('span','cmprice',c.price==null?'No price yet':px(c.price)),el('span','cmmove '+(c.changePct>0?'good':c.changePct<0?'bad':''),c.changePct==null?'':(c.changePct>0?'▲ ':c.changePct<0?'▼ ':'')+pct(c.changePct,2)),badge(m,t),el('span','cmbuild',c.buildup?c.buildup.kind:''));return b}));
  if(had){const p=tiles.querySelector('[aria-pressed=true]');if(p)p.focus()}}
 function choose(id){sel=id;C=null;side='';try{localStorage.setItem('vx-commodity',id)}catch(e){}paint();paintChart();loadChart()}

 /* the checklist, or the open trade */
 const unfolded=new Set(),folded=(id,t,body)=>{const d=el('details','cmfold',el('summary',null,t),body);d.open=unfolded.has(id);d.ontoggle=()=>d.open?unfolded.add(id):unfolded.delete(id);return d};
 const steps=l=>el('ul','cmsteps',...l.map(c=>el('li',c.ok?'yes':'no',el('i',null,c.ok?'✓':c.ok==null?'?':'✕'),el('b',null,c.name),el('span',null,c.text))));
 function ladder(t,now){ /* stop, entry, the point where the stop moves, and target on one line */
  const lo=t.initialStop,hi=t.target,pos=v=>Math.max(0,Math.min(100,(v-lo)/(hi-lo)*100)),three=t.entry+t.side*D.rules.toEntryAt*t.risk;
  const b=el('div','cmladder'),bar=el('div','cmbar'),part=el('span');const a=pos(t.entry),z=pos(now);part.style.left=Math.min(a,z)+'%';part.style.width=Math.abs(z-a)+'%';part.className=z>=a?'good':'bad';bar.append(part);
  for(const [v,c] of [[t.stop,'s'],[t.entry,'e'],[three,'m']]){const i=el('i',c);i.style.left=pos(v)+'%';bar.append(i)}const n=el('i','n');n.style.left=z+'%';bar.append(n);
  b.append(bar,el('div','cmmarks',el('span',null,'First stop '+px(t.initialStop)),el('span',null,'Target '+px(t.target))));b.setAttribute('role','img');b.setAttribute('aria-label',`Stop ${px(t.stop)}, entry ${px(t.entry)}, now ${px(now)}, target ${px(t.target)}`);return b}
 function paintSide(){
  const c=card();if(!c)return;if(same('side',[c.id,c.trade,c.buy,c.sell,c.gates,c.note,side,D.on]))return;
  if(c.trade){const t=c.trade.t;fill(right,el('h2',null,`${t.side>0?'Bought':'Sold'} on paper at ${hm(t.openedAt)}`),el('div','cmresult '+tone(c.trade.liveNet),el('strong',null,plus(c.trade.liveNet)),el('span',null,'after costs, '+times(c.trade.liveR))),ladder(t,t.last),
    el('dl','cmfacts two',fact('Quantity',t.quantity),fact('Risk at the start',inr(t.riskInr)),fact('Entry',px(t.entry)),fact('Stop now',px(t.stop)+(t.stopAtEntry?' (entry price)':''))),
    el('p','cmnote',t.stopAtEntry?'The stop is at the entry price. The trade is kept open for the full target.':`At ${px(t.entry+t.side*D.rules.toEntryAt*t.risk)} the stop moves to the entry price.`),folded('why'+t.id,'Why this trade',steps(t.checks)));return}
  const pick=D.rules.buyOnly?'buy':side||(c.sell&&c.sell.state!=='NONE'?'sell':c.buy&&c.buy.state!=='NONE'?'buy':c.ema!=null&&c.price<c.ema?'sell':'buy'),s=c[pick];
  const seg=el('div','cmseg',...[['buy','Buy'],['sell','Sell']].map(([k,t])=>{const b=button(t,()=>{side=k;paintSide()});b.setAttribute('aria-pressed',String(k===pick));return b}));seg.setAttribute('role','group');seg.setAttribute('aria-label','Which checklist');if(D.rules.buyOnly)seg.hidden=true;
  const n=s?s.checks.filter(x=>x.ok).length:0;
  fill(right,el('div','cmtop',el('h2',null,'What is missing for a trade'),seg),el('p','cmsay',!s?c.note:s.state==='REFUSED'?`A ${pick} signal is there, but only ${n} of ${s.checks.length} signal checks pass.`:s.state==='READY'?'All signal checks pass.':s.text),
   s&&s.checks.length?steps(s.checks):null,s&&s.stop?el('p','cmnote',`If it passes: entry about ${px(s.price)}, stop ${px(s.stop)}, target ${px(s.target)}.`):null,el('h3',null,'Always needed'),c.gates.length?steps(c.gates):el('p','cmnote','Shows when the first candles are here.'))}
 function paintBelow(){
  const c=card();if(!c)return;const v=D.inventory.find(x=>x.type===(c.id==='NATGAS'?'gas':c.id==='CRUDE'?'oil':''));if(same('below',[c.id,c.contract,c.bid,c.ask,c.volume,c.oi,c.buildup,c.note,v&&[v.next,v.how,v.value]]))return;const b=c.buildup;
  fill(below,el('h2',null,c.name),el('dl','cmfacts',fact('Contract',c.contract||NA),fact('One lot',`${c.lot}; 1 point is ${inr(c.perPoint)}`),fact('Buyers and sellers at',c.bid&&c.ask?`${px(c.bid)} and ${px(c.ask)}`:NA),fact('Volume today',c.volume==null?NA:big(c.volume)+' lots'),fact('Open positions',c.oi==null?NA:big(c.oi)),fact('Most one lot may lose',inr(c.riskLimit)),
    fact('Last candle',c.candleAt?`${when(c.candleAt)} (${D.frame} min)`:NA),v?fact('Next inventory report',weekday(v.next)+(v.dateChecked?'':' (holidays of that year not checked)')):fact('Inventory report','No weekly one'),v?fact('Last report',v.how?v.how+(v.value?'. '+v.value:''):'Not confirmed yet'):null),
   b?el('p','cmsay',el('b',null,b.kind+'. '),b.text+'. This is information, not a trade signal.'):null,c.note&&c.note!=='Watching'?el('p','cmnote',c.note+'.'):null,c.sizeWarning?el('p','cmwarn',c.sizeWarning):null)}

 /* ---------- the chart ---------- */
 const plot=el('div','cmplot'),title=el('h2'),key=el('p','cmkey',...[['up','Rising'],['down','Falling'],['ema','50 EMA'],['fib','Fibonacci level']].map(([k,t])=>el('span',null,el('i',k),t)));chartBox.append(el('div','cmtop',title,key),plot);
 let width=0;new ResizeObserver(e=>{const w=Math.round(e[0].contentRect.width);if(w&&Math.abs(w-width)>1){width=w;requestAnimationFrame(paintChart)}}).observe(plot);
 function paintChart(){
  const c=card(),W=plot.clientWidth,H=430;if(!c||W<80)return;title.textContent=C?`${c.name}, ${C.frame}-minute candles`:c.name;
  if(!C||!C.candles||C.candles.length<2){plot.replaceChildren(el('p','cmnote',C?'No candles yet. They come after you log in to Upstox; '+(c.note||'').replace(/^./,x=>x.toLowerCase())+'.':'Loading'));return}
  const R=74,T=12,B=26,VH=44,pw=W-R,show=Math.max(40,Math.min(C.candles.length,Math.floor(pw/7))),k=C.candles.slice(-show),bw=pw/k.length,t0=k[0][0],open=(C.trades||[]).find(t=>t.open);
  let lo=Math.min(...k.map(x=>x[3])),hi=Math.max(...k.map(x=>x[2]));for(const x of k)if(x[6]!=null){lo=Math.min(lo,x[6]);hi=Math.max(hi,x[6])}if(open){lo=Math.min(lo,open.stop,open.target);hi=Math.max(hi,open.stop,open.target)}const pad=(hi-lo)*.05||1;lo-=pad;hi+=pad;
  const y=v=>T+(hi-v)/(hi-lo)*(H-T-B-VH),x=i=>(i+.5)*bw,f=v=>v.toFixed(1),last=k[k.length-1],now=C.id===c.id&&c.price!=null?c.price:last[4];
  const s=svg('svg',{width:W,height:H,role:'img','aria-label':`${c.name}, last price ${px(now)}, 50 EMA ${px(last[6])}`}),line=(v,cl,x1=0)=>s.append(svg('line',{x1,x2:pw,y1:f(y(v)),y2:f(y(v)),class:cl}));
  let seen='',at=-99;k.forEach((z,i)=>{const d=day(z[0]*1000),h=hm(z[0]*1000),gx=x(i);if(d!==seen){if(seen){s.append(svg('line',{x1:gx-bw/2,x2:gx-bw/2,y1:T,y2:H-B,class:'grid'}))}seen=d;if(gx>16&&gx<pw-34&&gx-at>62){s.append(svg('text',{x:gx,y:H-7},dm(z[0]*1000)));at=gx+20}}else if(h.endsWith(':00')&&gx-at>62&&gx<pw-20){s.append(svg('text',{x:gx,y:H-7,'text-anchor':'middle'},h));at=gx}});
  const fib=C.fib,labels=[],over=[];if(fib)for(const [n,v] of Object.entries(fib.levels))if(v>lo&&v<hi){line(v,'fib');const ly=y(v);if(!labels.some(q=>Math.abs(q-ly)<14)){labels.push(ly);over.push(svg('text',{x:4,y:f(ly-4),class:'flabel'},`${n}  ${px(v)}`))}}
  const mv=Math.max(...k.map(z=>z[5]))||1,p={up:['','',''],down:['','','']},half=Math.max(.7,Math.min(5,bw*.34));
  k.forEach((z,i)=>{const q=p[z[4]>=z[1]?'up':'down'],cx=x(i),a=y(Math.max(z[1],z[4])),b=Math.max(a+1,y(Math.min(z[1],z[4]))),v=H-B-z[5]/mv*(VH-6);q[0]+=`M${f(cx)} ${f(y(z[2]))}V${f(y(z[3]))}`;q[1]+=`M${f(cx-half)} ${f(a)}H${f(cx+half)}V${f(b)}H${f(cx-half)}Z`;q[2]+=`M${f(cx-half)} ${f(v)}H${f(cx+half)}V${H-B}H${f(cx-half)}Z`});
  for(const u of ['up','down'])s.append(svg('path',{d:p[u][2],class:'vol '+u}),svg('path',{d:p[u][0],class:'wick '+u}),svg('path',{d:p[u][1],class:'body '+u}));
  let e='';k.forEach((z,i)=>{if(z[6]!=null)e+=(e?'L':'M')+f(x(i))+' '+f(y(z[6]))});s.append(svg('path',{d:e,class:'ema'}),...over);
  const tags=[{v:now,c:'now',t:px(now)}];
  for(const t of C.trades||[]){const i=(t.at-t0)/(60*C.frame);if(i<0)continue;const gx=Math.min(pw-4,x(i)),gy=y(t.entry),d=t.side>0?1:-1;s.append(svg('path',{d:`M${f(gx)} ${f(gy+d*3)}l-6 ${d*11}h12Z`,class:'mark'}));if(t.exit!=null&&t.exitAt){const j=Math.min(k.length-1,(t.exitAt-t0)/(60*C.frame)-.5);if(j>=0)s.append(svg('line',{x1:gx,y1:gy,x2:x(j),y2:y(t.exit),class:'path'}),svg('circle',{cx:x(j),cy:y(t.exit),r:4,class:'out'}))}}
  if(open){const gx=Math.max(0,x((open.at-t0)/(60*C.frame)));for(const [v,cl,n] of [[open.target,'target','Target'],[open.entry,'entry','Entry'],[open.stop,'stop','Stop']]){if(cl==='stop'&&v===open.entry)continue;line(v,cl,gx);tags.push({v,c:cl,t:n+' '+px(v)})}}else line(now,'last');
  tags.sort((a,b)=>b.v-a.v);tags.forEach(t=>t.y=y(t.v));for(let i=1;i<tags.length;i++)tags[i].y=Math.max(tags[i].y,tags[i-1].y+19);for(let i=tags.length-1,m=H-B-6;i>=0;i--){tags[i].y=Math.min(tags[i].y,m);m=tags[i].y-19}
  for(const t of tags){const w=t.c==='now'?R-6:Math.max(R-6,t.t.length*6.9+8);s.append(svg('rect',{x:W-w,y:t.y-9,width:w,height:18,rx:3,class:'tag '+t.c}),svg('text',{x:W-w/2,y:t.y+4.5,class:'tagt '+t.c,'text-anchor':'middle'},t.t))}
  const cross=svg('line',{y1:T,y2:H-B,class:'cross',visibility:'hidden'}),tip=el('div','cmtip');tip.hidden=true;s.append(cross);
  plot.onpointermove=ev=>{const r=plot.getBoundingClientRect(),i=Math.max(0,Math.min(k.length-1,Math.floor((ev.clientX-r.left)/bw))),z=k[i];cross.setAttribute('x1',x(i));cross.setAttribute('x2',x(i));cross.setAttribute('visibility','visible');tip.hidden=false;tip.replaceChildren(el('b',null,when(z[0]*1000)),el('span',null,`Open ${px(z[1])}, close ${px(z[4])}`),el('span',null,`High ${px(z[2])}, low ${px(z[3])}`),el('span',null,`50 EMA ${px(z[6])}, volume ${big(z[5])}`));tip.style.left=Math.max(0,Math.min(pw-tip.offsetWidth,x(i)+(x(i)>pw/2?-tip.offsetWidth-12:12)))+'px'};
  plot.onpointerleave=()=>{cross.setAttribute('visibility','hidden');tip.hidden=true};plot.replaceChildren(s,tip)}
 async function loadChart(){const id=card()?card().id:sel,d=await get(API+'/chart?id='+id);if(d&&d.id===(card()?card().id:sel)){C=d;paintChart()}}

 /* ---------- trades, signals not taken, results ---------- */
 const trades=el('div','cm'),refused=el('div','cm'),results=el('div','cm'),openIds=new Set();
 const more=(id,cells,cols,body)=>{const tr=el('tr');cells.forEach((c,i)=>tr.append(el('td',null,c)));const x=el('tr','cmmore'),td=el('td');td.colSpan=cols;x.append(td);const b=button('',()=>{openIds.has(id)?openIds.delete(id):openIds.add(id);set()},'cmlink');const set=()=>{const o=openIds.has(id);x.hidden=!o;b.textContent=o?'Close':'Details';b.setAttribute('aria-expanded',String(o));if(o&&!td.firstChild)td.append(body())};tr.lastChild.append(b);set();return[tr,x]};
 const word=s=>badge(s>0?'Buy':'Sell',s>0?'good':'bad');
 function paintTrades(){
  if(same('trades',D.trades.map(r=>[r.t.id,r.t.status,r.t.stop,r.t.status==='OPEN'?Math.round(r.liveNet):r.t.netInr])))return;
  const body=r=>()=>{const t=r.t;return el('div','cmdetail',el('dl','cmfacts',fact('Trade number',t.id),fact('Strategy',`${t.strategy} (${t.version})`),fact('Contract',t.contract),fact('Signal',when(t.signalAt)+' at '+px(t.signalPrice)),fact('Quantity',t.quantity),fact('Risk at the start',inr(t.riskInr)),fact('Before costs',t.grossInr==null?'Still open':plus(t.grossInr)),fact('Costs',inr(t.costsInr==null?t.plannedCosts:t.costsInr)+(t.costsInr==null?' planned':'')),fact('Positions then',t.buildup||NA)),
    el('h3',null,'Stop changes'),t.stops.length?el('ul','cmplain',...t.stops.map(s=>el('li',null,`${when(s.at)}: from ${px(s.from)} to ${px(s.to)}. ${s.why}.`))):el('p','cmnote','The stop was not moved.'),el('h3',null,'Checks at the entry'),steps(t.checks))};
  trades.replaceChildren(el('section','panel',el('h2',null,'Paper trades'),el('p','viewlead','One lot of futures each. The amounts under stop and target are what it would lose or make after costs. Results are after brokerage, taxes and one tick of worse price.'),D.trades.length?table(['Time','Commodity','Side','Entry','Stop','Target','Exit','How it ended','Result',''],D.trades.flatMap(r=>{const t=r.t,o=t.status==='OPEN',n=o?r.liveNet:t.netInr;
   return more(t.id,[when(t.openedAt),what(t),word(t.side),px(t.entry),under(px(t.initialStop),`${plus(-t.riskInr)} if hit`,t.stops.length?'moved to '+px(t.stop):null),under(px(t.target),`${plus(Math.abs(t.target-t.entry)*t.perPoint-t.plannedCosts)} if reached`),o?'':px(t.exit),o?badge('Open','wait'):under(t.exitReason,when(t.closedAt)),el('span','cmnum '+tone(n),plus(n)),''],10,body(r))}),'Paper trades'):el('p','cmnote','No trade yet. Every check must pass first, so some days have none.')))}
 function paintRefused(){
  if(same('ref',D.refusals.map(r=>[r.id,r.at,r.looks,r.tradedLater])))return;
  refused.replaceChildren(el('section','panel',el('h2',null,'Signals that were not traded'),el('p','viewlead','Each line is one cross of the 50 EMA, with the reason it was left out the last time it was checked.'),D.refusals.length?table(['Last checked','Commodity','Side','Price','What was missing',''],D.refusals.flatMap(r=>{const bad=r.checks.filter(c=>!c.ok);
   return more(r.id,[when(r.at),el('b',null,r.name),word(r.side),px(r.price),el('span','cmwhy',r.tradedLater?'Traded a little later':bad.map(c=>c.name).join(', ')||r.reason),''],6,()=>el('div','cmdetail',el('p','cmsay',r.reason+'.'),el('p','cmnote',`Planned: stop ${px(r.stop)}, target ${px(r.target)}. Checked ${r.looks} ${r.looks===1?'time':'times'}, first at ${when(r.first)}. ${r.contract}.`),steps(r.checks)))}),'Signals that were not traded'):el('p','cmnote','Nothing yet.')))}
 const statRow=s=>[el('b',null,s.name),s.trades,s.won,s.lost,s.winPct==null?'–':Math.round(s.winPct)+'%',s.won?plus(s.avgProfit):'–',s.lost?plus(s.avgLoss):'–',s.profitFactor==null?'–':s.profitFactor.toFixed(2),inr(s.drawdownInr),plus(s.perTradeInr),el('span','cmnum '+tone(s.netInr),plus(s.netInr))],statHeads=['','Trades','Won','Lost','Won in %','Average win','Average loss','Profit factor','Biggest fall','Per trade','Total'];
 const testBox=el('div'),statBox=el('section','panel'),testRun=button('Test on past prices',async()=>{testRun.disabled=true;const t=await get(API+'/history-test',{method:'POST'});if(t){D.test=t;paintTest()}},'primary');
 results.append(statBox,el('section','panel',el('h2',null,'Test on past prices'),el('p','viewlead','Plays the rules over the last weeks of the current contracts, with costs: the ones in use now and the older sets, to compare. Early weeks of a contract have little trade, so read it with care. Late or missing reports cannot be replayed.'),testRun,testBox));
 function paintResults(){
  if(same('stats',D.stats))return;const a=D.stats[0];
  fill(statBox,el('h2',null,'Results so far'),el('p','cmsay',!a.trades?`No finished trade yet. The goal to compare with is ${a.goalPct}% won.`:`${Math.round(a.winPct)}% of ${a.trades} finished ${a.trades===1?'trade':'trades'} won. The goal to compare with is ${a.goalPct}%${a.trades<30?', but fewer than 30 trades prove nothing yet':a.goalMet?', and it is met':', and it is not met'}.`),a.trades?el('p','cmnote',`${a.targets} reached the full target, ${a.atEntry} came back to the entry price. Costs so far ${inr(a.costsInr)}.`):null,a.trades?table(statHeads,D.stats.filter(s=>s.trades||s.name==='All').map(statRow),'Results'):null)}
 function paintTest(){
  const t=D.test||{};testRun.disabled=t.state==='RUNNING';if(same('test',t))return;
  testBox.replaceChildren(...(t.state==='RUNNING'?[el('p','cmnote','Running: '+t.note)]:t.state==='FAILED'?[el('p','cmwarn','The test stopped: '+t.note)]:t.state==='DONE'?[t.totals?table(['All four together','Candles','Trades','Won','Total'],t.totals.map(x=>[el('span',null,el('b',null,x.rules),x.inUse?' (in use)':''),x.frame+' min',x.trades,x.won,el('span','cmnum '+tone(x.netInr),x.trades?plus(x.netInr):'–')]),'Rules compared'):el('span'),el('h3',null,'For each commodity'),table(['Commodity','Rules','Candles','Days','Trades','Won in %','Full target','Profit factor','Biggest fall','Per trade','Total','Signals left out, main reasons'],t.rows.map(r=>[el('b',null,r.commodity),r.rules||'',r.frame+' min',r.days,r.stats.trades,r.stats.winPct==null?'–':Math.round(r.stats.winPct)+'%',r.stats.targets,r.stats.profitFactor==null?'–':r.stats.profitFactor.toFixed(2),inr(r.stats.drawdownInr),r.stats.trades?plus(r.stats.perTradeInr):'–',el('span','cmnum '+tone(r.stats.netInr),plus(r.stats.netInr)),el('span','cmwhy',r.note||`${r.refused} of ${r.signals}: ${r.mainReasons.join(', ')}`)]),'History test'),el('p','cmnote',`Tested ${when(t.at)}, last ${t.days} days. A row with fewer than 30 trades proves nothing.`)]:[]))}

 function paint(){if(!D)return;if(!D.cards.some(c=>c.id===sel))sel=D.cards[0].id;paintHead();paintProvider();paintPauses();paintTiles();paintSide();paintBelow();paintTrades();paintRefused();paintResults();paintTest()}
 function take(d){if(d&&d.cards){lost=false;D=d;paint()}else if(D){lost=true;paintHead()}else wait.textContent='The app does not answer. Is it running, and are you signed in?'}
 let candleAt='';let asking=false;async function tick(){if(asking)return;asking=true;let d;try{d=await get(API)}finally{asking=false}if(!on)return;take(d);const c=card(),k=c?[c.id,c.candleAt,c.trade&&c.trade.t.stop,c.trade&&c.trade.t.id].join():'';if(k!==candleAt||!C||beat++%10===0){candleAt=k;loadChart()}else paintChart()}
 window.VxCommodityKit={el,badge,fact,button,table,what,under,get,same,px,inr,plus,big,tone,when,hm};
 window.VxCommodity={live,trades,refused,results,start(){if(on)return;on=true;tick();timer=setInterval(tick,3000)},stop(){on=false;clearInterval(timer)}};
})();
