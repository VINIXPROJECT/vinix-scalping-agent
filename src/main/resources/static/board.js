/* Suggestions, results per strategy, EMA and VWAP signals, and the notification centre. It reads and shows; the only button that starts something is the history test. */
(()=>{'use strict';
 const el=(t,c,...k)=>{const e=document.createElement(t);if(c)e.className=c;for(const x of k)if(x!=null)e.append(x);return e};
 /* every answer and every failure is noted, so the strip on top of the pages can say how fresh they are */
 const net={ok:null,bad:new Map()};
 const get=async(u,o)=>{const k=u.split('?')[0].split('/').pop();let why;try{const r=await fetch(u,{cache:'no-store',...o});if(r.ok){const d=await r.json();net.ok=Date.now();net.bad.delete(k);paintStrip();return d}why=r.status===401||r.status===403?'you are signed out':'the app answered with an error ('+r.status+')'}catch(e){why='the app does not answer'}net.bad.set(k,why);paintStrip();return null};
 const IST={timeZone:'Asia/Kolkata'},NA='N/A';
 const today=()=>new Date().toLocaleDateString('en-CA',IST),dayOf=t=>new Date(t).toLocaleDateString('en-CA',IST);
 const when=t=>{if(!t)return NA;const d=new Date(t),h=d.toLocaleTimeString('en-IN',{...IST,hour:'2-digit',minute:'2-digit',hour12:false});return dayOf(t)===today()?h:d.toLocaleDateString('en-IN',{...IST,day:'numeric',month:'short'})+' '+h};
 const num=(v,d=2)=>v==null?NA:Number(v).toLocaleString('en-IN',{minimumFractionDigits:d,maximumFractionDigits:d});
 const whole=v=>v==null?NA:Number(v).toLocaleString('en-IN',{maximumFractionDigits:2});
 const inr=v=>v==null?NA:(Math.round(v)<0?'−₹':'₹')+Math.abs(Math.round(v)).toLocaleString('en-IN');
 const signed=v=>v==null?NA:(Math.round(v)>0?'+':'')+inr(v);
 const tone=v=>v==null||Math.round(v)===0?'':v>0?'good':'bad';
 const text=v=>v==null||v===''?NA:String(v).replace(/^LOCAL:? (.)/,(_,c)=>c.toUpperCase());
 const words=v=>v==null?NA:String(v).toLowerCase().replace(/_/g,' ').replace(/^./,c=>c.toUpperCase());
 const option=(v,t,s)=>{const o=el('option',null,t);o.value=v;o.selected=v===s;return o};
 const same=(()=>{const m={};return(k,v)=>{const s=JSON.stringify(v);if(m[k]===s)return true;m[k]=s;return false}})();
 const store=(k,v)=>{try{if(v===undefined)return JSON.parse(localStorage.getItem(k)||'null');localStorage.setItem(k,JSON.stringify(v))}catch(e){return null}};
 const pick=(label,make)=>{const s=el('select');s.setAttribute('aria-label',label);const w=el('label','bdpick',el('span',null,label),s);w.select=s;w.fill=(items,v)=>s.replaceChildren(...items.map(([a,b])=>option(a,b,v)));if(make)make(w);return w};
 const strip=el('div','bdstrip'),stripText=el('span'),stripBad=el('div','bdalarm'),again=el('button','bdlink','Try again');again.type='button';again.onclick=()=>{connect();refreshAll()};strip.append(stripText);stripBad.setAttribute('role','alert');stripBad.hidden=true;let health=null,healthAt=0;
 function paintStrip(){const age=net.ok?Math.round((Date.now()-net.ok)/1000):null,l=[...new Set(net.bad.values())].map(w=>'This page could not be updated: '+w+'.');
  if(!l.length&&age!=null&&age>45)l.push('Nothing new has arrived for '+age+' seconds.');if(health&&Date.now()-healthAt<60000)for(const p of health.problems||[])l.push(p+'.');
  stripText.textContent=(net.ok?'Last updated '+new Date(net.ok).toLocaleTimeString('en-IN',{...IST,hour12:false}):'Not updated yet')+'. '+(lineOk?'Changes arrive by themselves.':'The live connection is off, so the page asks every 5 seconds.')+(health&&!health.marketOpen?' The market is closed.':'');
  const text=l.join(' ');if(same('strip',text))return;stripBad.hidden=!text;stripBad.replaceChildren(...(text?[el('p',null,text+(net.bad.size?' The figures below are old.':'')),again]:[]))}
 async function loadHealth(){const d=await get('/api/v1/board/health');if(d){health=d;healthAt=Date.now();paintStrip()}}
 const table=(heads,rows,cls)=>{const t=el('table',cls),h=el('tr'),b=el('tbody');heads.forEach(x=>{const c=el('th',null,x);c.scope='col';h.append(c)});rows.forEach(r=>b.append(r instanceof Node?r:el('tr',null,...r.map(c=>c instanceof Node&&c.tagName==='TD'?c:el('td',null,c)))));t.append(el('thead',null,h),b);return el('div','bdscroll',t)};
 const td=(v,c)=>el('td',c,v);

 /* ---------- suggestions ---------- */
 const ACT={'BUY CE':['Buy call (CE)','good'],'BUY PE':['Buy put (PE)','bad'],BUY:['Buy','good'],SELL:['Sell','bad'],WAIT:['Wait','wait'],SKIP:['Skip','skip']};
 const KIND={EXECUTED:'Real trade',ORDER:'Real order, not filled',PAPER:'Paper trade',SUGGESTION:'Suggestion only'};
 const RISK={APPROVED:['Approved','good'],REJECTED:['Rejected','bad'],PENDING:['Pending',''],NOT_EVALUATED:['Not evaluated',''],SHADOW_ONLY:['Shadow only: too big for a real trade','']},MODE={LIVE:'Live (real money)',PAPER:'Paper',SHADOW:'Shadow (background test)'};
 const ratio=v=>v==null?NA:'1 to '+num(v),RES={WON:'Won',LOST:'Lost',EVEN:'Breakeven'};
 const sug=el('div','bd'),F=Object.assign({symbol:'',strategy:'',agent:'',status:'',timeframe:'',mode:'',days:'1'},store('vx-sug-filter')||{});F.days='1';
 const picks={symbol:pick('Instrument'),strategy:pick('Strategy'),agent:pick('Agent'),status:pick('Status'),timeframe:pick('Timeframe'),mode:pick('Mode'),days:pick('Period')};
 picks.days.fill([['1','Today'],['7','7 days'],['31','31 days']],F.days);
 const clear=el('button','bdlink','Clear filters');clear.type='button';clear.onclick=()=>{for(const k in F)F[k]=k==='days'?F.days:'';store('vx-sug-filter',F);limit=60;paintSug(true)};
 for(const k in picks)picks[k].select.onchange=e=>{F[k]=e.target.value;limit=60;store('vx-sug-filter',F);k==='days'?loadSug():paintSug(true)};
 const sugInfo=el('p','bdnote'),sugList=el('div','bdlist'),more=el('button','bdmore','Show more');more.type='button';more.onclick=()=>{limit+=60;paintSug(true)};let limit=60,S=null;const openRows=new Set(),cards=new Map();
 const key=el('p','bdkey',...[['good','Rising market or profit'],['bad','Falling market or loss'],['wait','Waiting'],['skip','Skipped']].map(([c,t])=>el('span',null,el('i',c),t)));
 sug.append(el('section','panel',el('h2',null,'Suggestions and trades'),el('p','viewlead','Everything the agents found, newest first. Open a line for the full reasoning. "Suggestion only" was never bought; "Paper trade" used no money.'),el('div','bdfilters',...Object.values(picks),clear),key,sugInfo,sugList,more));
 const fact=(k,v,c)=>el('div',null,el('dt',null,k),el('dd',c||null,v));
 const group=(h,...f)=>el('div','bdgroup',el('h3',null,h),el('dl',null,...f));
 function detail(r){const st=r.status,live=r.mode==='LIVE',rk=RISK[r.riskEngine]||[NA,''];return el('div','bdbody',
  el('div','bdwhy',el('p',null,el('b',null,'Why: '),text(r.entryReason)),r.rejectReason?el('p',null,el('b',null,'Why not: '),text(r.rejectReason)):null,el('p',null,el('b',null,'Risk Engine: '),el('span',rk[1]||null,rk[0]),r.riskReason?`. ${r.riskReason}`:''),el('p',null,el('b',null,'Exit: '),r.exitReason?r.exitReason:st==='OPEN'?'Still open':NA)),
  group('Decision',fact('Agent',text(r.agent)),fact('Strategy',text(r.strategy)),fact('Version',text(r.version)),fact('Setup',words(r.family)),fact('Timeframe',text(r.timeframe)),fact('Market',words(r.regime)),fact('Direction',r.bias==='UP'?'Up':r.bias==='DOWN'?'Down':words(r.bias)),fact('Rule score (not a chance)',r.score==null?NA:Math.round(r.score)+' of 100'),fact('ML win chance',r.mlProbability==null?NA:Math.round(r.mlProbability*100)+'%'),fact('Mode',MODE[r.mode]||NA),fact('Order',text(r.order))),
  group('Option',fact('Strike',whole(r.strike)),fact('Expiry',text(r.expiry)),fact(r.kind==='EXECUTED'?'Entry price (Upstox)':'Entry price',num(r.entry)),r.kind==='EXECUTED'?fact('Suggested entry',num(r.plannedEntry)):null,fact(r.closed?'Exit price':'Price now',num(r.current)),fact('Stop',num(r.stop)),fact('Target',num(r.target)),fact('Index entry',num(r.indexEntry)),fact('Index stop',num(r.indexStop)),fact('Index target',num(r.indexTarget))),
  group('Risk and gain',fact('Risk',inr(r.risk)),fact('Risk with charges',inr(r.netRisk)),fact('Possible gain',inr(r.reward)),fact('Gain after charges',inr(r.netReward)),fact('Risk to gain',ratio(r.rr)),fact('Risk to gain after charges',ratio(r.netRr)),fact('Charges at the stop (estimate)',inr(r.costsStop)),fact('Charges at the target (estimate)',inr(r.costs))),r.rrProblem?el('p','bdnote',r.rrProblem+'.'):null,
  group('Size and money',fact('Suggested quantity',whole(r.recommended)),fact('Lots',whole(r.lots)),fact('Money needed',inr(r.required)),fact('Free money at entry',inr(r.available)),fact('Free money now',inr(r.availableNow)),fact('Cost of the bid-ask gap now',inr(r.spreadCost))),
  live?group('At Upstox (confirmed)',fact('Bought',whole(r.bought)),fact('Sold',whole(r.sold)),fact('Still held',r.open==null?'Not known yet':whole(r.open)),fact('Fill against expected price',r.slippage==null?NA:Math.round(r.slippage)===0?'as expected':inr(Math.abs(r.slippage))+(r.slippage>0?' worse':' better'))):null,
  r.simBought!=null?group(live?'Paper copy (simulated)':'Paper quantities (simulated)',fact('Bought',whole(r.simBought)),fact('Sold',r.simSold==null?'Not seen':whole(r.simSold)),fact('Still open',r.simOpen==null?'Not known':whole(r.simOpen)),live?fact('Paper result',signed(r.simResult),tone(r.simResult)):null):null,
  group('Result',fact('Open result',signed(r.unrealised),tone(r.unrealised)),fact('Before charges',signed(r.gross),tone(r.gross)),fact('After charges',signed(r.realised),tone(r.realised)),fact('Counted as',RES[r.result]||NA),fact('Where it comes from',text(r.resultFrom)),fact('Time held',r.minutes==null?NA:Math.round(r.minutes)+' min'),fact('Closed',when(r.closed))),
  r.riskNote?el('p','bdnote',r.riskNote):null)}
 function card(r){const [t,c]=ACT[r.action]||[text(r.action),'skip'],d=el('details','bdrow '+c),res=r.realised!=null?r.realised:r.unrealised;d.open=openRows.has(r.id);
  const s=el('summary',null,el('span','bdtime',when(r.at)),el('span','bdact '+c,t+(r.action==='WAIT'&&r.side?r.side==='PE'?' for a put':' for a call':'')),el('span','bdname',el('b',null,r.option||r.symbol||NA),el('small',null,`${text(r.strategy)}${r.times>1?`, ${r.times} times`:''}`)),
   el('span','bdkind '+String(r.kind).toLowerCase(),(KIND[r.kind]||'')+(r.overBudget?' (too big)':r.mode==='SHADOW'&&r.kind==='PAPER'?' (test)':'')),el('span','bdstate',words(r.status)),
   el('span','bdprice',r.entry==null?text(r.rejectReason||r.entryReason):`${num(r.entry)} → ${num(r.current)}`),el('span','bdres '+tone(res),r.kind==='SUGGESTION'?'':signed(res)));
  d.append(s);const fill=()=>{if(d.open&&d.children.length<2)d.append(detail(r))};d.ontoggle=()=>{d.open?openRows.add(r.id):openRows.delete(r.id);fill()};fill();return d}
 function paintSug(){if(!S)return;const rows=S.rows||[],uniq=k=>[...new Set(rows.map(r=>r[k]).filter(v=>v!=null))].sort();
  for(const [k,all] of [['symbol','All'],['strategy','All'],['agent','All'],['status','All'],['timeframe','All'],['mode','All']]){const v=uniq(k);if(F[k]&&!v.includes(F[k]))v.push(F[k]);if(!same('f'+k,[v,F[k]]))picks[k].fill([['',all],...v.map(x=>[x,k==='status'||k==='mode'?words(x):x])],F[k])}
  const on=rows.filter(r=>['symbol','strategy','agent','status','timeframe','mode'].every(k=>!F[k]||r[k]===F[k])),show=on.slice(0,limit),n=k=>on.filter(r=>r.kind===k).length;
  sugInfo.textContent=rows.length?`${on.length} lines. Real trades: ${n('EXECUTED')}. ${n('ORDER')?'Real orders not filled: '+n('ORDER')+'. ':''}Paper trades: ${n('PAPER')}. Suggestions only: ${n('SUGGESTION')}.${S.total>rows.length?` Showing the newest ${rows.length} of ${S.total}.`:''}`:'Nothing yet in this period. Lines appear here by themselves during market hours.';
  more.hidden=on.length<=limit;const keep=new Set();
  const nodes=show.map(r=>{const sig=JSON.stringify(r),had=cards.get(r.id);keep.add(r.id);if(had&&had.sig===sig)return had.node;const node=card(r);cards.set(r.id,{sig,node});return node});for(const id of [...cards.keys()])if(!keep.has(id))cards.delete(id);
  let at=sugList.firstChild;for(const x of nodes){if(x===at){at=at.nextSibling;continue}sugList.insertBefore(x,at)}while(at){const nx=at.nextSibling;at.remove();at=nx}}
 async function loadSug(){const d=await get('/api/v1/board/suggestions?days='+F.days);if(d){S=d;paintSug()}}

 /* ---------- by strategy ---------- */
 const perf=el('div','bd'),G={days:'31',strategy:'',version:'',symbol:'',regime:'',mode:''},gp={days:pick('Period'),strategy:pick('Strategy'),version:pick('Rule version'),symbol:pick('Instrument'),regime:pick('Market'),mode:pick('Mode')},perfInfo=el('p','bdnote'),perfBox=el('div'),lifeBox=el('div');
 gp.days.fill([['1','Today'],['7','7 days'],['31','31 days'],['366','All']],G.days);gp.mode.fill([['','All'],['PAPER','Paper'],['SHADOW','Shadow (tests)'],['LIVE','Live']],'');for(const k of ['strategy','version','symbol','regime'])gp[k].fill([['','All']],'');
 for(const k in gp)gp[k].select.onchange=e=>{G[k]=e.target.value;loadPerf()};
 perf.append(el('section','panel',el('h2',null,'Results by strategy'),el('p','viewlead','Each rule version and each mode has its own line, so real and simulated results are never added together. Open a line for the instrument, the kind of market and the setup.'),el('div','bdfilters',...Object.values(gp)),perfInfo,perfBox),
  el('section','panel',el('h2',null,'From suggestion to trade'),el('p','viewlead','Every suggestion is counted once, however often the agent looked at it.'),lifeBox));
 const HEAD=['Trades','Won','Lost','Breakeven','Win rate','Before charges','After charges','Risk to gain','Net risk to gain','Profit factor','Worst fall','Time held','Bought / sold'];
 const cells=m=>[td(whole(m.trades)+(m.open?` (${m.open} open)`:'')),td(m.finished?m.won:NA),td(m.finished?m.lost:NA),td(m.finished?m.even:NA),td(m.winRate==null?NA:Math.round(m.winRate)+'%'),td(signed(m.gross),tone(m.gross)),td(signed(m.net),'bdstrong '+tone(m.net)),td(ratio(m.averageRr)),td(ratio(m.averageNetRr)),td(m.profitFactor==null?NA:num(m.profitFactor)),td(m.drawdown==null?NA:inr(m.drawdown)),td(m.minutes==null?NA:Math.round(m.minutes)+' min'),td(`${whole(m.bought)} / ${whole(m.sold)}`)];
 const openPerf=new Set();let PF=null;const modeName=m=>m==='LIVE'?'Live':m==='SHADOW'?'Shadow':m==='PAPER'?'Paper':NA;
 function paintPerf(){const d=PF;if(!d)return;for(const [k,list] of [['strategy',d.names],['version',d.versions],['symbol',d.symbols],['regime',d.regimes]])if(!same('p'+k,[list,G[k]]))gp[k].fill([['','All'],...(list||[]).map(x=>[x,k==='regime'?words(x):x])],G[k]);
  const all=d.strategies||[],l=all.filter(m=>m.trades||m.overBudget),over=all.filter(m=>m.overBudget);
  perfInfo.replaceChildren(...(all.length?[el('span',null,'Win rate is won divided by won and lost; breakeven is in neither. Breakeven means within 5% of the money at risk. Paper and Shadow are simulated, and all charges are estimates. Fewer than 20 finished trades say very little.'),over.length?el('span','bdaside',' Kept out of this table because one lot was above your risk limit: '+over.map(m=>`${m.overBudget} of ${m.strategy}${m.overBudgetNet==null?'':' ('+signed(m.overBudgetNet)+')'}`).join(', ')+'.'):null].filter(Boolean):['No records in this period.']));
  const rows=[];for(const m of l){const b=el('button','bdlink',m.strategy);b.type='button';b.setAttribute('aria-expanded',String(openPerf.has(m.id)));b.onclick=()=>{openPerf.has(m.id)?openPerf.delete(m.id):openPerf.add(m.id);paintPerf()};rows.push(el('tr',null,el('td',null,b,el('small','bdver',`${m.version||'version not recorded'}, ${modeName(m.mode)}`)),...cells(m)));
   if(openPerf.has(m.id))for(const [h,list] of [['Instrument',m.bySymbol],['Market',m.byRegime],['Setup',m.byFamily]])for(const x of list||[])rows.push(el('tr','bdsub',td(`${h}: ${h==='Instrument'?x.name:words(x.name)}`),...cells(x)))}
  perfBox.replaceChildren(rows.length?table(['Strategy',...HEAD],rows,'bdwide'):'');
  lifeBox.replaceChildren(all.length?table(['Strategy','Suggestions','Times looked','Waiting','Turned down','Accepted','Followed on paper','Bought for real'],all.map(m=>[el('td',null,m.strategy,el('small','bdver',`${m.version||'version not recorded'}, ${modeName(m.mode)}`)),whole(m.suggestions),whole(m.looks),whole(m.waiting),whole(m.rejected),whole(m.accepted),whole(m.simulated),whole(m.executed)]),'bdwide'):'')}
 async function loadPerf(){const q=new URLSearchParams(G),d=await get('/api/v1/board/performance?'+q);if(d){PF=d;paintPerf()}}

 /* ---------- EMA and VWAP ---------- */
 const sig=el('div','bd'),vwBox=el('div','bdcards'),emaBox=el('div'),bigBox=el('div'),gateBox=el('div'),histBox=el('div'),testBox=el('div'),run=el('button','bdrun','Test on the last 60 days');run.type='button';
 run.onclick=async()=>{run.disabled=true;await get('/api/v1/board/backtest',{method:'POST'});loadSig()};
 sig.append(el('section','panel',el('h2',null,'Price against VWAP'),el('p','viewlead','VWAP is the average price of the day, weighted by volume, read from the index future. Above it the VWAP agent looks only for calls, below it only for puts. It trades on paper only.'),vwBox),
  el('section','panel',el('h2',null,'EMA 50 against EMA 200'),el('p','viewlead','The left part shows where the two averages stand now. A Golden or Death Cross is only the moment they change places; you get a notification then.'),bigBox),
  el('section','panel',el('h2',null,'EMA values and crossovers'),el('p','viewlead','Only finished candles count, so a cross cannot appear and vanish again.'),emaBox),
  el('section','panel',el('h2',null,'Crossover history'),histBox),
  el('section','panel',el('h2',null,'Test on past prices'),el('p','viewlead','Replays the price part of both rules on past candles of the index futures, with costs. Order flow and option prices of the past are not stored, so this is a first check, not proof.'),run,testBox),
  el('section','panel',el('h2',null,'May the main scalper use these signals?'),el('p','viewlead','Not before every line below is met. Until then the main scalper only writes down whether EMA and VWAP agreed with its trade, and decides as before.'),gateBox));
 const badge=(t,c)=>el('span','bdact '+c,t);
 function paintSig(d){if(same('sig',d))return;
  vwBox.replaceChildren(...d.vwap.map(v=>{const i=v.idea||{},c=!v.known?'skip':v.choppy?'skip':v.side>0?'good':v.side<0?'bad':'wait';return el('article','bdcard '+c,el('header',null,el('b',null,v.symbol),badge(!v.known?'Not known yet':v.choppy?'No direction':v.side>0?'Above: calls only':v.side<0?'Below: puts only':'On VWAP',c)),
   el('dl',null,fact('Future now',num(v.price)),fact('VWAP',num(v.vwap)),fact('Crossed in 30 min',v.crossings==null?NA:v.crossings===1?'once':v.crossings+' times'),fact('Rule score',i.score==null?NA:i.score+' of 100'),fact('Read from',text(v.source)),fact('Last candle',v.candle?`${when(v.candle)}, ${v.ageSeconds<60?'just finished':Math.floor(v.ageSeconds/60)+' min old'}`:NA)),v.problem&&v.known?el('p','bdold','Too old to use: no idea is taken from it.'):null,
   el('p',null,v.known?v.text[0].toUpperCase()+v.text.slice(1)+'.':'Shows after about 20 minutes of trading.'),i.setup?el('p','bdnote',`${i.setup} at ${when(i.at)}: ${i.result||i.refusal||''}`):null)}));
  bigBox.replaceChildren(d.major.length?table(['Index','Candles','Now','EMA 50','EMA 200','Candle','Last cross','When'],d.major.map(m=>[m.symbol,m.frame,m.above==null?NA:badge(m.above?'▲ EMA 50 above':'▼ EMA 50 below',m.above?'good':'bad'),num(m.ema50),num(m.ema200),when(m.candle),m.event?badge((m.eventUp?'▲ ':'▼ ')+m.event+(m.eventNew?' (new)':''),m.eventUp?'good':'bad'):'None in the loaded candles',m.eventAt?when(m.eventAt):NA])):el('p','bdnote','Not known yet. It needs 300 finished candles.'));
  emaBox.replaceChildren(table(['Index','Candles','EMA 5','EMA 13','EMA 26','EMA 50','EMA 200','5 / 13','13 / 26','26 / 50','Last cross','Candle','Pairs known'],d.ema.map(r=>{const side=k=>{const a=(r.above||{})[k];return a==null?NA:badge(a?'▲ Up':'▼ Down',a?'good':'bad')};return[el('b',null,r.symbol),r.frame,...['5','13','26','50','200'].map(k=>num(r.ema[k])),side('5/13'),side('13/26'),side('26/50'),r.last?r.last.name.replace(/EMA (\d+) crossed (\w+) EMA (\d+)/,'$1 crossed $2 $3'):NA,r.last?when(r.last.at):NA,`${r.known} of 3${r.problem==='EMA_STALE'?', old':''}`]})));
  histBox.replaceChildren(d.history.length?table(['Seen','Index','Candles','Cross','Price','Candle'],d.history.map(h=>[when(h.seen),h.symbol,h.frame,badge((h.up?'▲ ':'▼ ')+h.name,h.up?'good':'bad'),num(h.price),when(h.candle)])):el('p','bdnote','No crossover seen yet since this was switched on.'));
  const b=d.backtest||{};run.disabled=b.state==='RUNNING';testBox.replaceChildren(b.state==='RUNNING'?el('p','bdnote',b.note):b.state==='FAILED'?el('p','bdnote','The test stopped: '+b.note):b.state==='DONE'?table(['Index','Rule','Days','Trades','Won','Average result','Newest 40%','Profit factor','Verdict'],b.rows.map(r=>[r.symbol,r.rule==='VWAP'?'VWAP scalp':'EMA crossover',r.days,r.trades,r.won,r.averageR==null?NA:num(r.averageR)+' of the risk',r.laterR==null?NA:num(r.laterR)+' of the risk',num(r.profitFactor),r.verdict==='TOO_FEW'?'Too few trades':r.verdict==='POSITIVE'?badge('Made money','good'):badge('Lost money','bad')])):'');
  const g=d.gate,share=v=>v==null?NA:(v>0?'+':v<0?'−':'')+Math.abs(v).toFixed(2)+' of the risk',learn=d.learning||[];if(!g){gateBox.replaceChildren(el('p','bdnote','Not available right now.'));return}const p=g.paired;
  gateBox.replaceChildren(...[...g.rules.flatMap(x=>[el('h3',null,`${x.name}: ${x.passed?'proven':'not proven yet'}`),table(['Needed','Now',''],x.checks.map(c=>[c.what,c.now,badge(c.ok?'✓ Met':'Not yet',c.ok?'good':'skip')]))]),
   el('h3',null,'The same scalper trades, with and without the signals'),table(['Trades','Number','Average result'],[['All',p.trades,share(p.meanR)],['EMA and VWAP agreed',p.kept,share(p.keptR)],['They did not agree',p.dropped,share(p.droppedR)]]),
   el('p','bdnote',{EARLY:`Too early: it needs ${p.needed} finished scalper trades with both readings.`,UNCLEAR:'No clear difference.',BETTER:'Trades where the signals agreed did clearly better.',STILL_LOSING:'Better with the signals, but still losing.',WORSE:'The signals would have made it worse.'}[p.verdict]||''),
   learn.length?el('h3',null,'Machine learning for each rule'):null,learn.length?table(['Rule','Checked trades','Days','State'],learn.map(x=>[x.name==='vwap'?'VWAP scalp':'EMA crossover',`${x.trades} of ${x.tradesNeeded}`,`${x.days} of ${x.daysNeeded}`,x.note])):null].filter(Boolean))}
 async function loadSig(){const d=await get('/api/v1/board/signals');if(d)paintSig(d)}

 /* ---------- notification centre ---------- */
 const bell=el('button','bdbell'),count=el('b'),drawer=el('aside','bddrawer'),nl=el('div','bdnotes'),nf=pick('Show'),done=el('button','bdlink','Mark all as read'),shut=el('button','bdlink','Close'),toasts=el('div','bdtoasts');let N={items:[],unread:0},nType='';
 bell.type=done.type=shut.type='button';bell.append('Alerts ',count);bell.setAttribute('aria-expanded','false');drawer.hidden=true;drawer.setAttribute('aria-label','Notifications');toasts.setAttribute('role','status');
 drawer.append(el('header',null,el('h2',null,'Notifications'),shut),el('div','bdfilters',nf,done),nl);nf.select.onchange=e=>{nType=e.target.value;paintNotes()};
 const show=v=>{drawer.hidden=!v;bell.setAttribute('aria-expanded',String(v));if(v){paintNotes();shut.focus()}else bell.focus()};bell.onclick=()=>show(drawer.hidden);shut.onclick=()=>show(false);drawer.onkeydown=e=>{if(e.key==='Escape')show(false)};
 done.onclick=async()=>{const d=await get('/api/v1/board/notices/read',{method:'POST'});if(d){N=d;paintNotes()}};
 const NT={GOOD:'good',BAD:'bad',WAIT:'wait',INFO:'skip'};
 function paintNotes(){count.textContent=N.unread||'';count.hidden=!N.unread;bell.setAttribute('aria-label',N.unread?`Alerts, ${N.unread} unread`:'Alerts');if(drawer.hidden)return;const types=[...new Set(N.items.map(x=>x.type))].sort();if(!same('nt',[types,nType]))nf.fill([['','Everything'],...types.map(t=>[t,t])],nType);
  const l=N.items.filter(x=>!nType||x.type===nType).slice(0,150);if(same('notes',l))return;nl.replaceChildren(...(l.length?l.map(x=>el('article','bdnotice '+(NT[x.tone]||'skip')+(x.read?'':' new'),el('header',null,el('b',null,x.title),el('time',null,when(x.at))),el('p',null,x.text))):[el('p','bdnote','No notifications yet.')]))}
 function toast(x){const t=el('button','bdtoast '+(NT[x.tone]||'skip'),el('b',null,x.title),el('span',null,x.text));t.type='button';t.onclick=()=>{t.remove();show(true)};toasts.append(t);while(toasts.children.length>3)toasts.firstChild.remove();setTimeout(()=>t.remove(),9000)}
 const LOUD=new Set(['Golden Cross','Death Cross','Trade opened','Target reached','Stop hit','Trade closed','Order problem','Data problem','Suggestion','ML model']);
 async function loadNotes(){const d=await get('/api/v1/board/notices');if(d){N=d;paintNotes()}}

 /* ---------- live line, with ordinary polling behind it ---------- */
 let page='',line=null,lineOk=false,soon=0;const load={sug:loadSug,perf:loadPerf,sig:loadSig};
 function connect(){if(!window.EventSource||line)return;line=new EventSource('/api/v1/board/live');line.onopen=()=>{lineOk=true;paintStrip()};line.onerror=()=>{lineOk=false;paintStrip();if(line&&line.readyState===2){line=null;setTimeout(connect,15000)}};
  line.addEventListener('notice',e=>{let x;try{x=JSON.parse(e.data)}catch(_){return}if(N.items.some(y=>y.id===x.id))return;N.items.unshift(x);N.unread++;paintNotes();if(LOUD.has(x.type)&&!document.hidden)toast(x)});
  line.addEventListener('changed',()=>{clearTimeout(soon);soon=setTimeout(()=>{if(!document.hidden&&load[page])load[page]()},300)})}
 function refreshAll(){loadHealth();loadNotes();if(load[page])load[page]()}
 let beat=0;setInterval(()=>{if(document.hidden)return;beat++;if(page&&beat%3===0)loadHealth();if(page)paintStrip();if(page==='sug'||page==='sig'&&beat%2===0||page==='perf'&&beat%6===0)load[page]();if(beat%(lineOk?24:3)===0)loadNotes()},5000);
 document.addEventListener('visibilitychange',()=>{if(!document.hidden)refreshAll()});
 window.VxBoard={sug,perf,sig,bell,start(){document.body.append(drawer,toasts);loadNotes();connect()},show(p){page=p||'';if(load[page]){({sug,perf,sig})[page].prepend(strip,stripBad);loadHealth();load[page]()}}};
})();
