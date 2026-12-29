/* VINIX app shell. Replaces the old single long page with seven places: Today, Trades, Chart, Crew, Strategy, Settings, Tools.
   It only re-houses the existing panels (every element id and every handler stays) and draws the Today page from read-only calls.
   Orders are still approved with the original ticket and its original buttons. */
(()=>{
 const $=id=>document.getElementById(id);
 const el=(tag,cls,...kids)=>{const e=document.createElement(tag);if(cls)e.className=cls;for(const k of kids)if(k!=null)e.append(k);return e};
 const get=async u=>{try{const r=await fetch(u,{cache:'no-store'});return r.ok?await r.json():null}catch(e){return null}};
 const inr=v=>{const n=Math.round(Number(v)||0);return(n<0?'−₹':'₹')+Math.abs(n).toLocaleString('en-IN')};
 const signed=v=>(Math.round(Number(v)||0)>0?'+':'')+inr(v);
 const num=v=>Number(v).toLocaleString('en-IN',{maximumFractionDigits:2});
 const IST={timeZone:'Asia/Kolkata'};
 const hm=t=>new Date(t).toLocaleTimeString('en-IN',{...IST,hour:'2-digit',minute:'2-digit',hour12:false});
 const day=t=>new Date(t).toLocaleDateString('en-CA',IST);
 const dayName=t=>day(t)===day(Date.now())?'Today':new Date(t).toLocaleDateString('en-IN',{...IST,day:'numeric',month:'short'});
 const tone=v=>Math.round(v)>0?'up':Math.round(v)<0?'down':'';
 const tradeName=s=>{const m=/^(.+?)\s+([\d.]+)\s+(CE|PE)\b/.exec(s||'');return m?`${m[1]} ${num(m[2])} ${m[3]==='CE'?'call':'put'}`:(s||'Trade')};

 /* ---------- plain-words help ---------- */
 const GLOSS=[
  ['Call (CE)','An option that gains when the index rises.'],
  ['Put (PE)','An option that gains when the index falls. The AI scalper takes puts on paper only.'],
  ['Stop','The price where a losing trade is closed, so one trade cannot hurt much.'],
  ['Target','The price where a winning trade is closed.'],
  ['Time stop','If a trade has not worked by this time, it is closed anyway.'],
  ['Paper trade','A pretend trade followed on live prices. No money is used.'],
  ['R','Your result measured against what you risked. +1R means you made as much as you risked, −1R means you lost all of it.'],
  ['Skip','The AI looked and chose not to trade.'],
  ['Sideways','Price keeps going back and forth in a narrow range. Quick trades usually fail here, so the AI mostly skips.'],
  ['Reclaim','Price fell below a recent low, failed to stay there and climbed back. The AI may buy a call on that.'],
  ['VWAP','The average price of the day so far (since 09:45). Above it buyers are in control, below it sellers.'],
  ['ATR','The normal size of a move over a short period.'],
  ['EMA 9 and EMA 21','A fast and a slow average of price. Fast above slow hints at a rise, below at a fall.'],
  ['Premium','The price of one option.'],
  ['Lot','The smallest quantity of an option you can buy.'],
  ['Spread','The gap between the buying and the selling price. A wide spread is a hidden cost.'],
  ['Open interest','How many contracts are still open. More means the option is easier to trade.'],
  ['Win rate','The share of finished trades that made money. It means little without the size of wins and losses.'],
  ['Profit factor','Money won divided by money lost. Above 1 is a profit.'],
  ['Drawdown','The biggest fall from a peak in your running total.'],
  ['50 EMA','The average price of the last 50 candles, with more weight on the newest. The commodity rules buy after a cross to above it and sell after a cross to below it.'],
  ['Retest','After a cross, price comes back to the line once more. If the line holds, the signal is stronger.'],
  ['Fibonacci level','A share of the last big move, such as 38% or 62%. Price often pauses or turns there.'],
  ['Long and short buildup','Price and the number of open contracts rise together (long), or price falls while they rise (short). It shows new traders coming in.'],
  ['1:5','The planned win is five times the planned loss. Most trades do not get that far.'],
  ['Safety check (audit)','The tests every trade must pass before you see it: costs, spread, timing and risk.']];
 const buildHelp=()=>{
  const d=el('dialog');d.id='vxHelp';
  const x=el('button',null,'Close');x.type='button';x.onclick=()=>d.close();
  const dl=el('dl');for(const [t,m] of GLOSS)dl.append(el('dt',null,t),el('dd',null,m));
  d.append(el('div','helphead',el('h2',null,'What the words mean'),x),dl);
  d.addEventListener('click',e=>{if(e.target===d)d.close()});
  document.body.append(d);return()=>d.showModal();
 };

 /* pages other than the dashboard only get the help button */
 if(!$('panel-strategy')||!$('ticket')||!$('fwdGroups')){
  const bar=document.querySelector('.topbar .wrap');
  if(bar&&!/[?&]embed=1/.test(location.search)){const b=el('button',null,'Help');b.type='button';b.onclick=buildHelp();bar.append(b)}
  return;
 }

 /* ---------- helpers that move existing blocks ---------- */
 const panelOf=id=>{const n=$(id);return n?n.closest('.panel'):null};
 /* cut one <h3> section out of a panel and return it as its own panel */
 const cut=(root,title)=>{
  if(!root)return null;
  const h=[...root.children].find(k=>k.tagName==='H3'&&k.textContent.trim().toLowerCase().startsWith(title));
  if(!h)return null;
  const p=el('div','panel');let n=h.nextElementSibling;
  const h2=el('h2',null,h.textContent.trim());p.append(h2);h.remove();
  while(n&&n.tagName!=='H3'){const nx=n.nextElementSibling;p.append(n);n=nx}
  return p;
 };
 /* fold the h3 sections of a panel, so its switches stay visible and its tables open on demand */
 const fold=root=>{
  if(!root)return root;let d=null;
  for(const k of [...root.children]){
   if(k.tagName==='H3'){d=el('details','fold',el('summary',null,k.textContent.trim()));root.insertBefore(d,k);k.remove()}
   else if(d)d.append(k);
  }
  return root;
 };
 const wrapFold=(title,...nodes)=>{const d=el('details','fold panel',el('summary',null,title));for(const n of nodes)if(n)d.append(n);return d};
 const lead=t=>el('p','viewlead',t);

 const ICON={
  today:'<path d="M3 11 12 4l9 7"/><path d="M6 10v10h12V10"/>',
  trades:'<path d="M4 7h16M4 12h16M4 17h10"/>',
  chart:'<path d="M7 4v3M7 15v4M17 5v4M17 16v3"/><rect x="5" y="7" width="4" height="8"/><rect x="15" y="9" width="4" height="7"/>',
  commodity:'<path d="M12 3c4 5 6 7.6 6 11a6 6 0 0 1-12 0c0-3.4 2-6 6-11z"/><path d="M9.5 14.5a2.6 2.6 0 0 0 2.5 2.6"/>',
  crew:'<circle cx="12" cy="8" r="4"/><path d="M4 20c1-4 4-6 8-6s7 2 8 6"/>',
  strategy:'<circle cx="12" cy="12" r="8"/><circle cx="12" cy="12" r="3"/>',
  settings:'<path d="M4 8h9M17 8h3M4 16h3M11 16h9"/><circle cx="15" cy="8" r="2"/><circle cx="9" cy="16" r="2"/>',
  tools:'<circle cx="10.5" cy="10.5" r="6"/><path d="m15 15 5 5"/>'};
 const icon=n=>{const s=el('span','ico');s.innerHTML=`<svg viewBox="0 0 24 24" aria-hidden="true">${ICON[n]}</svg>`;return s};

 /* ---------- gather the old page ---------- */
 const main=document.querySelector('main.wrap'),topbar=document.querySelector('header.topbar'),footer=document.querySelector('footer');
 const safety=$('safetyPanel'),fwd=panelOf('fwdGroups'),scan=$('panel-scanner'),contracts=$('panel-contracts');
 const secAccess=cut(safety,'dashboard access'),secAuto=cut(safety,'auto-trading'),secPilot=cut(safety,'ai pilot'),secExpiry=cut(safety,'expiry-day'),secAlerts=cut(safety,'telegram');
 const secSkips=cut(fwd,'ai scalper skips'),secBy=cut(fwd,'by strategy'),secRecent=cut(fwd,'recent');
 {const h=safety.querySelector('h2');if(h)h.textContent='Loss limits';const f=fwd.querySelector('h2');if(f)f.textContent='How the agent is doing'}
 if(secSkips)secSkips.querySelector('h2').textContent='Were the skips right?';
 const session=el('div','panel',el('h2',null,'Starting and signing out'));
 {const a=document.querySelector('.autostart:has(#autoStart)')||($('autoStart')&&$('autoStart').closest('label'));if(a)session.append(a);if($('logout'))session.append(el('p',null,$('logout')))}

 /* boxes this file draws itself */
 const now=el('section','now');now.id='vxNow';now.setAttribute('aria-live','polite');
 const openToday=el('div','opens'),openAll=el('div','opens'),money=el('section','panel money2'),looks=el('section','panel looks'),team=el('section','panel looks team'),doneBox=el('div','panel'),proofBox=el('div','panel'),facts=el('div','panel'),aiBox=el('div','panel'),crewBox=el('div','panel'),localBox=el('div','panel'),perfBox=el('div','panel'),skipBox=el('div','panel');const market=window.VxMarket,board=window.VxBoard,goods=window.VxCommodity,goodsLab=window.VxCommodityLab,duoBox=el('div','panel');
 const ticket=$('ticket');

 const crewFrame=el('iframe');crewFrame.title='The crew at work';
 const VIEWS={
  today:{label:'Today',nodes:[now,ticket,el('div','cols',el('div','col',el('h2','sect','Open trades'),openToday,team,looks),el('div','col side',money))]},
  trades:{label:'Trades',subs:[
   ...(board?[['suggest','Suggestions',[board.sug]],['strategies','By strategy',[board.perf]]]:[]),
   ['open','Open now',[openAll,wrapFold('Full table',panelOf('paperRunRows'))]],
   ['finished','Finished',[doneBox,wrapFold('Full table',secRecent)]],
   ['score','Scoreboard',[duoBox,perfBox,fwd,secBy,facts]],
   ['proof','Real-money check',[proofBox]],
   ['skips','Skipped',[skipBox,secSkips]],
   ['ideas','Recommendations',[lead('Every idea the agent sent for your approval, and what happened to it.'),panelOf('rows'),panelOf('pnlChart')]]]},
  chart:market?{label:'Market',subs:[['map','Live market',[market.node]],...(board?[['signals','EMA and VWAP',[board.sig]]]:[]),['index','Index chart',[$('chartFrame')]]]}:{label:'Chart',nodes:[$('chartFrame')]},
  ...(goods?{commodity:{label:'Commodity',subs:[['live','Live',[goods.live]],['trades','Paper trades',[goods.trades]],['left','Not traded',[goods.refused]],['results','Results',[goods.results]],...(goodsLab?[['lab','Strategy lab',[goodsLab.lab]],['agents','Agents',[goodsLab.agents]],['past','Past test',[goodsLab.past]],['learn','Learning',[goodsLab.learn]]]:[])]}}:{}),
  crew:{label:'Crew',nodes:[crewFrame]},
  strategy:{label:'Strategy',subs:[
   ['active','Active strategy',[panelOf('modes')]],
   ['helpers','AI helpers',[localBox,crewBox,aiBox,lead('Helpers that judge, label and pick. "Shadow" means they only watch and learn.'),fold($('aiPanel')),fold($('ctxPanel')),fold($('pickPanel'))]],
   ['find','Find a strategy',[$('finderPanel'),$('researchPanel')]],
   ['history','Test on history',[$('historyPanel'),$('btDetail')]]]},
  settings:{label:'Settings',subs:[
   ['mode','Trading mode',[$('modeBar'),wrapFold('Advanced: change single switches',$('livePanel'),secAuto,secPilot,secExpiry)]],
   ['limits','Loss limits',[safety]],
   ['alerts','Alerts',[secAlerts]],
   ['account','Upstox account',[panelOf('brokerAccount'),wrapFold('All money figures',document.querySelector('.funds'),$('metrics'))]],
   ['access','Access',[secAccess,session]]]},
  tools:{label:'Tools',subs:[
   ['scan','Live scan',[scan.querySelector('.two'),$('setupsPanel'),$('diagnostics')]],
   ['checks','Safety checks',[panelOf('auditList'),panelOf('refRows')]],
   ['contracts','Contracts',[...contracts.children]],
   ['orders','Order checks',[...$('panel-broker').children].filter(n=>n!==safety&&n!==$('livePanel')&&!n.querySelector('#brokerAccount'))],
   ['review','AI review',[...$('panel-research').children]]]}
 };

 /* ---------- shell ---------- */
 const app=el('div','app'),rail=el('nav','rail'),body=el('div','page');rail.setAttribute('aria-label','Main');
 rail.append(el('div','railbrand','VINIX'));
 const navBtns={},viewEls={},subBtns={},subEls={};
 for(const [k,v] of Object.entries(VIEWS)){
  const b=el('button','navbtn',icon(k),el('span','navtext',v.label));b.type='button';b.onclick=()=>go(k);navBtns[k]=b;rail.append(b);
  const s=el('section','view v-'+k);s.hidden=true;s.setAttribute('aria-label',v.label);viewEls[k]=s;
  if(v.nodes)s.append(...v.nodes.filter(Boolean));
  else{
   const bar=el('div','subs');bar.setAttribute('role','group');bar.setAttribute('aria-label',v.label+' sections');s.append(bar);subBtns[k]={};subEls[k]={};
   for(const [id,label,nodes] of v.subs){
    const t=el('button','subtab',label);t.type='button';t.onclick=()=>go(k,id);bar.append(t);subBtns[k][id]=t;
    const box=el('div','subview',...nodes.filter(Boolean));box.hidden=true;subEls[k][id]=box;s.append(box);
   }
  }
 }
 const dots=el('div','raildots'),dot={};
 for(const [k,t] of [['auth','Upstox'],['feed','Live prices'],['agent','Agent']]){const d=el('div','raildot',el('i'),el('span',null,t));dot[k]=d;dots.append(d)}
 const helpBtn=el('button','railhelp','What the words mean');helpBtn.type='button';helpBtn.onclick=buildHelp();
 rail.append(dots,helpBtn);

 const title=el('h1',null,'Today'),modeBtn=el('button','modebadge','Checking mode…'),exit=el('button','exitbtn','Emergency exit');
 modeBtn.type=exit.type='button';modeBtn.onclick=()=>go('settings','mode');exit.onclick=()=>window.emergencyExit&&emergencyExit();
 exit.title='Ask Upstox to close the agent\'s positions and stop new buys';
 const pend=el('button','pendbar');pend.type='button';pend.hidden=true;pend.onclick=()=>go('today');
 const offline=el('p','offline','The app is not answering. Check that it is still running in IntelliJ.');offline.hidden=true;
 body.append(el('header','head',title,el('div','headright',board?board.bell:null,modeBtn,exit)),pend,offline);
 if($('emergencyResult'))body.append($('emergencyResult'));
 if($('error'))body.append($('error'));
 body.append(...Object.values(viewEls));
 app.append(rail,body);document.body.prepend(app);
 /* what is left of the old page stays in the document (its scripts still write to it) but is not shown */
 const attic=el('div');attic.hidden=true;attic.id='vxAttic';attic.append(topbar,main);if(footer)attic.append(footer);document.body.append(attic);if(board)board.start();

 let cur='today';const lastSub={};
 function go(v,sub,quiet){
  if(!VIEWS[v])v='today';cur=v;
  for(const k in viewEls){viewEls[k].hidden=k!==v;navBtns[k].toggleAttribute('aria-current',k===v);if(k===v)navBtns[k].setAttribute('aria-current','page')}
  if(VIEWS[v].subs){
   const ids=VIEWS[v].subs.map(x=>x[0]);sub=ids.includes(sub)?sub:lastSub[v]||ids[0];lastSub[v]=sub;
   for(const id of ids){subEls[v][id].hidden=id!==sub;subBtns[v][id].setAttribute('aria-pressed',String(id===sub))}
  }else sub='';
  title.textContent=VIEWS[v].label;
  if(board)board.show(v==='trades'&&sub==='suggest'?'sug':v==='trades'&&sub==='strategies'?'perf':v==='chart'&&sub==='signals'?'sig':'');
  if(market)v==='chart'&&sub==='map'?market.start():market.stop();
  if(goods)v==='commodity'?goods.start():goods.stop();if(goodsLab)v==='commodity'?goodsLab.start():goodsLab.stop();
  if(v==='chart'&&(!market||sub==='index')){const f=$('chartFrame');if(f&&!f.getAttribute('src'))f.setAttribute('src','/chart.html?embed=1')}
  if(v==='crew'&&!crewFrame.getAttribute('src')){crewFrame.src='/crew.html?embed=1';
   crewFrame.onload=()=>{try{const b=crewFrame.contentDocument.body,fit=()=>{const h=Math.ceil(b.getBoundingClientRect().height);if(h&&Math.abs(h-(parseFloat(crewFrame.style.height)||0))>=1)crewFrame.style.height=h+'px'};new ResizeObserver(()=>requestAnimationFrame(fit)).observe(b);fit()}catch(e){crewFrame.style.height='1600px'}}}
  if((v==='tools'||v==='trades')&&typeof drawCharts==='function')try{drawCharts()}catch(e){}
  if(!quiet){const h='#'+v+(sub?'/'+sub:'');if(location.hash!==h)history.pushState(null,'',h);window.scrollTo(0,0)}
  paintPending();
 }
 const fromHash=()=>{const [v,s]=location.hash.slice(1).split('/');go(v||'today',s,true)};
 window.addEventListener('popstate',fromHash);

 /* ---------- Today: the one thing to know or do now ---------- */
 let S={},A={},auth=false,seen=0,nowSig='';
 const hasTicket=()=>!!ticket.querySelector('.ticket-title');
 const isPending=()=>!!ticket.querySelector('[data-created]');
 function nowState(){
  const u=A.universe||{},open=!!u.regularSession;
  if(!seen)return{k:'wait',h:'Checking your setup…',p:''};
  if(!auth)return open?{k:'act',h:'Log in to Upstox',p:'The agent cannot see prices until you log in. This is needed once each trading day.',b:['Log in to Upstox','login']}
   :{k:'calm',h:'The market is closed',p:'Log in to Upstox before 09:15 on the next trading day and the agent can start with the market.',b:['Log in to Upstox','login']};
  if(!u.connected)return{k:open?'act':'calm',h:open?'Live prices are not coming in':'The market is closed',p:open?'You are logged in, but the price feed is not connected.':'You are logged in. Prices connect again when the market opens.',b:['Connect live prices','feed']};
  if(!A.running)return{k:open?'act':'calm',h:'The agent is stopped',p:open?'Everything is connected. Start the agent to look for trades.':'Everything is connected. Start it now and it waits for the market to open.',b:['Start the agent','start']};
  const ds=(safetyData&&safetyData.dayStop)||{};
  if(ds.paused)return{k:'stop',h:'Trading is paused',p:(ds.reason||'A daily limit was reached').replace(/^./,c=>c.toUpperCase())+'. No new trades will be suggested until the pause ends.',s:['Stop the agent','stop']};
  if(!open)return{k:'calm',h:'Ready for the market to open',p:'The agent is running and waits for the next session.',s:['Stop the agent','stop']};
  return{k:'good',h:'Watching the market',p:modeNow==='FULL'?'The agent places real orders by itself, inside your limits.':modeNow==='SEMI'?'When it finds a trade, it shows here and waits 60 seconds for your approval.':'When it finds a trade, it follows it on paper. No money is used.',s:['Stop the agent','stop']};
 }
 function act(what,btn){
  if(what==='login'){location.href=$('loginLink').getAttribute('href');return}
  if(btn)btn.disabled=true;
  if(what==='feed')prepareMarket();else agent(what);
  setTimeout(()=>{nowSig='';paintNow()},2500);
 }
 function paintNow(){
  const t=hasTicket();ticket.hidden=!t;now.hidden=t&&isPending();
  now.classList.toggle('slim',t);
  const n=nowState(),u=A.universe||{},sig=JSON.stringify([n,auth,u.connected,A.running]);
  if(sig!==nowSig){nowSig=sig;now.dataset.k=n.k;now.replaceChildren();
   const text=el('div','nowtext',el('h2',null,n.h),n.p?el('p',null,n.p):null);
   now.append(text);
   const pair=n.b||n.s;if(pair){const b=el('button',n.b?'primary big':'quiet',pair[0]);b.type='button';b.onclick=()=>act(pair[1],b);now.append(b)}
   if(seen&&!(auth&&u.connected&&A.running)){
    const steps=el('ol','steps');[['Log in',auth],['Live prices',!!u.connected],['Agent',!!A.running]].forEach(([l,ok])=>{const li=el('li',ok?'done':'',l);li.append(el('span','sr',ok?' done':' not done'));steps.append(li)});now.append(steps)}
  }
  for(const [k,ok] of [['auth',auth],['feed',!!u.connected],['agent',!!A.running]])dot[k].dataset.ok=String(ok);
  paintPending();
 }
 function paintPending(){
  const p=hasTicket()&&isPending();pend.hidden=!p||cur==='today';navBtns.today.toggleAttribute('data-alert',p);
  if(p){const s=$('ticketSecs');pend.textContent=`A trade is waiting for you${s?` (${s.textContent} seconds left)`:''}. Open it`}
  document.title=p?'● Trade waiting · VINIX':'VINIX';
 }

 /* ---------- open trades as cards with a stop-to-target track ---------- */
 /* what the option itself made: its own stop or target counts, as on the performance page */
 const made=x=>x.asTradedKnown?x.asTradedPnlInr:x.pnlKnown&&!x.exitStale?x.pnlInr:null;
 let fwdData=null,safetyData=null,skipData=null,modeNow='',modeLabel='';
 /* copies that only score Scout, Strategist and Hunter are not trades of their own */
 const isCopy=x=>/^(Crew AI (skip|pick|passed over): |Compare: |Order-flow scalp|Lab: Flow research)/.test(x.strategy||'');
 const crewSaid=x=>[x.crewNote?x.crewNote.split(':')[0]+' said skip':'',x.exitAdvisedInr!=null?'exit watch said leave at '+hm(x.exitAdvisedAt):''].filter(Boolean).join(', ');
 function openList(){
  const paper=((fwdData&&fwdData.recent)||[]).filter(x=>x.status==='OPEN'&&!isCopy(x)).map(x=>({name:tradeName(x.symbol),raw:x.symbol,tag:'Paper',strat:x.strategy+(x.setup==='RECLAIM'?' (reclaim)':''),
   opt:x.entry>0&&!x.sellKey?{in:x.entry,at:x.asTradedKnown?x.asTradedExit:x.liveBid,sold:x.asTradedKnown,stop:x.premiumStop,target:x.premiumTarget,qty:x.quantity}:null,
   stop:x.underlyingStop,target:x.underlyingTarget,entry:x.underlyingEntry,at:x.liveUnderlying,pnl:x.asTradedKnown?x.asTradedPnlInr:x.liveBid>0?x.livePnlInr:null,sold:x.asTradedKnown?`Already sold: the option reached its ${/stop/i.test(x.asTradedOutcome||'')?'stop':'target'} at ${num(x.asTradedExit)}. This result is final; only the index is still followed.`:'',by:x.timeStop,since:x.created,und:x.underlyingSymbol,said:crewSaid(x),why:[x.crewNote,x.exitAdvisedWhy].filter(Boolean).join('. ')}));
  const real=((S&&S.trades)||[]).filter(x=>x.status==='OPEN').map(x=>({name:tradeName((x.contract&&x.contract.tradingSymbol)||x.instrument),raw:(x.contract&&x.contract.tradingSymbol)||'',tag:'Real',strat:x.setup||'',
   opt:{in:x.entry,at:Number((S.prices||{})[x.instrument])||0,stop:x.stop,target:x.target,qty:x.quantity},
   stop:x.stop,target:x.target,entry:x.entry,at:Number((S.prices||{})[x.instrument])||0,pnl:x.pnl,by:x.timeStop,since:x.created,und:'Option price'}));
  return [...real,...paper];
 }
 function track(t){
  const span=t.target-t.stop,ok=span&&isFinite(span)&&t.stop>0&&t.target>0;if(!ok)return null;
  const pos=v=>Math.max(0,Math.min(100,(v-t.stop)/span*100)),w=el('div','track'),line=el('div','trackline');
  if(t.entry>0){const e=el('i','tentry');e.style.left=pos(t.entry)+'%';e.title='Entry '+num(t.entry);line.append(e)}
  if(t.at>0){const f=el('i','tfill'),a=pos(t.entry),b=pos(t.at);f.style.left=Math.min(a,b)+'%';f.style.width=Math.abs(b-a)+'%';f.dataset.t=b>=a?'up':'down';const d=el('i','tnow');d.style.left=b+'%';d.dataset.t=b>=a?'up':'down';line.append(f,d)}
  w.append(line,el('div','tracklabels',el('span','down',(t.und==='Option price'?'Stop ':'Index stop ')+num(t.stop)),el('span','mid',t.at>0?`${t.und} now ${num(t.at)}`:'Waiting for a price'),el('span','up',(t.und==='Option price'?'Target ':'Index target ')+num(t.target))));
  return w;
 }
 /* the option's own prices for one unit; the bar below them is the index */
 function optPrices(o){if(!o)return null;const p=v=>v>0?'₹'+num(v):'—',c=(k,v,t)=>el('div',t||'',el('span',null,k),el('b',null,v));return el('div','optpx',c('Bought at',p(o.in)),c(o.sold?'Sold at':'Option now',p(o.at)),c('Option stop',p(o.stop),'down'),c('Option target',p(o.target),'up'),c('Quantity',o.qty>0?String(o.qty):'—'))}
 let openSig='';
 function paintOpen(){
  const list=openList(),sig=JSON.stringify(list);if(sig===openSig&&openToday.firstChild)return;openSig=sig;
  for(const box of [openToday,openAll]){box.replaceChildren();
   if(!list.length){box.append(el('p','none','No open trades. When the agent takes one, you can follow it here from stop to target.'));continue}
   for(const t of list){
    const top=el('div','otop',el('div',null,el('strong',null,t.name),el('small',null,[t.strat,'opened '+hm(t.since),t.by?'closes by '+hm(t.by):''].filter(Boolean).join(', '))),
     el('div','opnl '+(t.pnl==null?'':tone(t.pnl)),t.pnl==null?'—':signed(t.pnl)));if(t.by&&!t.sold)top.insertBefore(el('div','oclock',el('small',null,'Time left'),clock(t.by,'closing')),top.lastChild);
    const c=el('article','ocard',top,optPrices(t.opt),track(t));c.title=t.raw||'';if(t.sold)c.append(el('p','msub',t.sold));if(t.said){const n=el('p','msub',t.said.replace(/^./,c=>c.toUpperCase()));n.title=t.why;c.append(n)}top.firstChild.firstChild.append(el('span','tag '+(t.tag==='Real'?'real':''),t.tag));box.append(c)}
  }
 }

 /* ---------- money, looks, finished ---------- */
 const closedList=()=>((fwdData&&fwdData.recent)||[]).filter(x=>x.status==='CLOSED'&&x.outcome!=='Not observed'&&!isCopy(x));
 const row=(k,v,cls)=>el('div','mrow',el('span',null,k),el('b',cls||'',v));
 function paintMoney(){
  const d=(safetyData&&safetyData.dayStop)||{},today=closedList().filter(x=>x.closed&&day(x.closed)===day(Date.now())&&made(x)!=null),paper=today.reduce((a,x)=>a+made(x),0);
  const lim=Number(d.limit||S.dailyLossLimit||0),lost=Math.max(0,-(Number(d.pnl)||0)),used=lim?Math.min(100,lost/lim*100):0;
  money.replaceChildren(el('h2',null,'Money today'));
  const net=Number(S.netPnlAfterCharges||0);
  money.append(el('div','mbig '+(seen?tone(net):''),seen?signed(net):'—'),el('p','msub','Real trades, after charges'));
  const m=el('div','lossbar');const f=el('span');f.style.width=used+'%';f.dataset.t=used>=50?'high':'';m.append(f);
  money.append(m,el('p','msub',lim?`${inr(lost)} of your ${inr(lim)} daily loss limit used`:'Daily loss limit not loaded yet'));
  const funds=$('availableFunds')?$('availableFunds').textContent.trim():'';
  money.append(row('Trades used',`${d.trades??S.dailyTrades??0} of ${d.tradeLimit??S.dailyTradeLimit??'—'}`),
   row('Paper trades today',today.length?`${signed(paper)} from ${today.length}`:'None finished',today.length?tone(paper):''),
   row('Available in Upstox',/₹|\d/.test(funds)?funds:auth?'Not loaded':'Log in to see'));
 }
 const CODE={SIDEWAYS:'Market is going sideways',FAILED_BREAKDOWN:'The fall did not hold',FAILED_BREAKOUT:'The rise did not hold',EXTENDED:'Price had already run too far',LATE:'Too late in the move',AGAINST_TREND:'Against the bigger trend',NO_CONFIRMATION:'No clear signal yet',LOW_ROOM:'Not enough room to the target',PREMIUM_NOT_CONFIRMING:'The option price was not following',PREMIUM_UNKNOWN:'No earlier option price to compare with',HIGH_VOLATILITY:'Market is too wild',LOW_VOLATILITY:'Market is barely moving',OTHER:'Did not like the setup'};
 const DEC={CALL:'Bought a call',PUT:'Bought a put',RECLAIM_CALL:'Bought a call',REJECTION_PUT:'Bought a put',WAIT_CALL:'Waiting to buy a call',WAIT_PUT:'Waiting to buy a put',EXPIRED:'Stopped waiting',SKIP:'Skipped',REJECTED:'Blocked by a rule',NO_ANSWER:'AI did not answer'};
 /* ---------- what every scalper is doing now, and the clocks ---------- */
 const left=t=>{const s=Math.ceil((Date.parse(t)-Date.now())/1000);return s>0?Math.floor(s/60)+':'+String(s%60).padStart(2,'0'):null};
 function clock(t,none){const c=el('b','clock');c.dataset.until=t;c.dataset.none=none||'now';tick(c);return c}
 function tick(c){const v=left(c.dataset.until),s=v||c.dataset.none;if(c.textContent!==s)c.textContent=s;c.classList.toggle('soon',!v||Date.parse(c.dataset.until)-Date.now()<60000)}
 setInterval(()=>{if(!document.hidden)document.querySelectorAll('.clock').forEach(tick)},1000);
 const plain=t=>String(t||'').replace(/^LOCAL:? ?/,'').replace(/ ?\(rule score[^)]*\)/,'').replace(/^./,c=>c.toUpperCase());
 const FLOWWHY={NO_FLOW:'order flow is not known',NO_FUTURE:'the index future was not found',STALE_FUTURE:'the price of the index future is too old',STALE_BOOK:'the order book is too old',INSUFFICIENT_CVD:'it has seen too little of today\'s buying and selling (the app started late or was restarted)',NO_FUTURE_CANDLES:'the future has no candles yet',STALE_FUTURE_CANDLES:'the candles of the future are too old',ZERO_VOLUME_CANDLES:'the index future trades too little',LOW_FUTURES_VOLUME:'the index future trades too little',MISSING_CANDLES:'candles of the index future are missing',INSUFFICIENT_FLOW_GROUPS:'too few kinds of signs agree'};
 const NOTYET={VWAP_UNKNOWN:'the average price is not known',VWAP_STALE:'the average price is too old',AGAINST_VWAP:'price is on the other side of the average price',NO_SETUP:'no setup',CHOPPY:'price keeps crossing the average price'};
 const TEAM=[['NORMAL','Normal scalper','Paper',/^AI scalp( \(too big\))?$/],['FLOW','Order-flow scalper','Paper',/^Order-flow scalp/],['VWAP','VWAP test','Test',/^Lab: VWAP/],['EMA','EMA crossover test','Test',/^Lab: EMA/],['CROSS','Golden / Death Cross test','Test',/^Lab: Golden/]];
 let teamData=null,teamSig='';
 function paintTeam(){
  const u=A.universe||{},on=!!(u.regularSession&&u.connected&&A.running),recent=((fwdData&&fwdData.recent)||[]).filter(x=>day(x.created)===day(Date.now())),sig=JSON.stringify([!!seen,on,u.regularSession,teamData,recent.map(x=>[x.id,x.status,made(x),x.asTradedKnown]),((skipData&&skipData.recent)||[])[0]]);
  if(sig===teamSig)return;teamSig=sig;const ul=el('ul','teamlist');
  for(const [id,name,tag,re] of TEAM){
   const d=(teamData||[]).find(x=>x.id===id)||{},mine=recent.filter(x=>re.test(x.strategy||'')),open=mine.filter(x=>x.status==='OPEN'),done=mine.filter(x=>x.status==='CLOSED'&&made(x)!=null),net=done.reduce((a,x)=>a+made(x),0),say=el('div','teamsay');let k='idle';
   const at=t=>hm(t)+' ';
   if(open.length){k='trade';for(const x of open)say.append(el('p',null,el('b',null,'In a trade: '),tradeName(x.symbol)+(x.asTradedKnown?', already sold':', closes in '),x.asTradedKnown?null:clock(x.timeStop,'a moment')))}
   else if(!seen)say.append(el('p',null,'Checking…'));
   else if(!on)say.append(el('p',null,u.regularSession?'Not looking: the agent is stopped or prices are not coming in.':'The market is closed.'));
   else if((d.waiting||[]).length){k='wait';for(const w of d.waiting)say.append(el('p',null,el('b',null,'Waiting: '),`${w.symbol} ${w.direction==='PUT'?'put if it falls to':'call if it rises to'} ${num(w.level)}, `,clock(w.until,'ending'),' left'))}
   else say.append(el('p',null,'Looking for a trade.'));
   let last='';
   if(id==='NORMAL'){const x=((skipData&&skipData.recent)||[]).slice().sort((a,b)=>Date.parse(b.at)-Date.parse(a.at)).find(x=>day(x.at)===day(Date.now())&&/^(SKIP|REJECTED|EXPIRED)$/.test(x.decision));if(x)last=at(x.at)+x.symbol+': '+lookWhy(x)}
   else if(id==='FLOW'){if(d.last)last=(d.at?at(d.at):'')+String(d.last).replace(/[A-Z_]{7,}/g,c=>FLOWWHY[c]||(c.includes('_')?c.toLowerCase().replace(/_/g,' '):c))}
   else if(d.at)last=at(d.at)+d.symbol+(d.setup?', '+d.setup:'')+': '+(d.notTaken?(NOTYET[d.notTaken]||d.notTaken):'taken on paper');
   if(last)say.append(el('p','msub','Last: '+last));
   ul.append(el('li',null,el('i','teamdot '+k),el('div','teamname',el('b',null,name),el('span','tag',tag)),say,el('div','teamres',el('b',done.length?tone(net):'',done.length?signed(net):'—'),el('small',null,done.length?done.length+(done.length===1?' trade today':' trades today'):'no trade today'))));
  }
  team.replaceChildren(el('h2',null,'What the scalpers are doing now'),ul,el('p','msub','All of this is on paper. Tests try new ideas and never use real money.'));
 }
 const lookWhy=x=>plain(/^(CALL|PUT|RECLAIM_CALL|REJECTION_PUT)$/.test(x.decision)||/^WAIT|^EXPIRED/.test(x.decision)?x.reason:x.decision==='SKIP'?CODE[x.code]||x.reason:x.code&&x.code!=='NO_ANSWER'?x.code.replace(/^[A-Z_]+: /,''):x.reason);
 function paintLooks(){
  const all=((skipData&&skipData.recent)||[]).slice().sort((a,b)=>Date.parse(b.at)-Date.parse(a.at)),list=all.filter(x=>day(x.at)===day(Date.now())).slice(0,6);
  looks.replaceChildren(el('h2',null,'What the normal scalper saw'));
  if(!list.length){looks.append(el('p','none','No looks yet today. It checks NIFTY, BANKNIFTY and SENSEX while the agent runs in market hours.'));return}
  const ul=el('ul','looklist');
  for(const x of list){const took=/^(CALL|PUT|RECLAIM_CALL|REJECTION_PUT)$/.test(x.decision);
   const why=took||/^WAIT|^EXPIRED/.test(x.decision)?x.reason:x.decision==='SKIP'?CODE[x.code]||x.reason:x.code&&x.code!=='NO_ANSWER'?x.code.replace(/^[A-Z_]+: /,'').replace(/^./,c=>c.toUpperCase()):x.reason;
   const li=el('li',null,el('time',null,hm(x.at)),el('b',null,x.symbol),el('span','dec '+(took?'took':''),DEC[x.decision]||x.decision),el('span','why',plain(why)));if(x.reason)li.title=x.reason;ul.append(li)}
  const more=el('button','textbtn','See whether the skips were right');more.type='button';more.onclick=()=>go('trades','skips');
  looks.append(ul,more);
 }
 let doneSig='';
 function paintDone(){
  const list=closedList(),sig=list.map(x=>x.id||x.closed).join();if(sig===doneSig&&doneBox.firstChild)return;doneSig=sig;
  doneBox.replaceChildren(el('h2',null,'Finished trades'));
  if(!list.length){doneBox.append(el('p','none','Nothing has finished yet.'));return}
  const tb=el('tbody'),t=el('table',null,(()=>{const h=el('thead'),r=el('tr');['Closed','Trade','Result','How it ended','Strategy'].forEach(x=>r.append(el('th',null,x)));h.append(r);return h})(),tb);
  for(const x of list){const r=el('tr',null,el('td',null,x.closed?dayName(x.closed)+' '+hm(x.closed):'—'),el('td',null,el('b',null,tradeName(x.symbol))),
    el('td',null,el('b',made(x)!=null?tone(made(x)):'',made(x)!=null?signed(made(x)):'Price unknown'),el('small',null,(x.r>0?'+':'')+Number(x.r).toFixed(1)+'R')),el('td',null,x.outcome,x.exitAdvisedInr!=null?el('small',null,`${signed(x.exitAdvisedInr)} if left when told`):null),el('td',null,x.strategy,x.crewNote?el('small',null,x.crewNote.split(':')[0]+' said skip'):null));r.title=x.symbol;tb.append(r)}
  doneBox.append(el('p','viewlead','Followed on live prices without money, after charges. Latest 50.'),el('div','scroll',t));
 }
 const table=(heads,rows,empty)=>{if(!rows.length)return el('p','none',empty);const h=el('tr');heads.forEach(x=>h.append(el('th',null,x)));const b=el('tbody');for(const r of rows){const tr=el('tr');r.forEach(c=>tr.append(el('td',null,c instanceof Node?c:String(c))));b.append(tr)}return el('div','scroll',el('table',null,el('thead',null,h),b))};
 const amt=(v,none)=>v==null?(none||'—'):el('b',tone(v),signed(v));
 const STATE={PAPER:['On paper','wait'],APPROVED:['Cleared','ok'],SUSPENDED:['Suspended','bad']};
 function paintProof(d){if(!d)return;const l=d.limits||{};
  proofBox.replaceChildren(el('h2',null,'May it trade real money by itself?'),el('p','viewlead',d.unavailable?'The check could not start, so no strategy can place real orders by itself. Restart the app.':d.required?`A strategy is cleared after ${l.minTrades} paper trades (each fixed rule on that same index) on ${l.minDays} different days that made money after charges, with a profit factor of ${l.minProfitFactor} or more. The AI scalper counts its plain calls on all three indices together, and also needs a profit on the index itself and on that kind of trade. Until then its trades stay on paper or wait for your approval. Trades you approve yourself are never stopped by this.`:'This check is switched off: strategies can place real orders without a paper record.'));
  proofBox.append(table(['Strategy','Status','Why','Result after charges','Trades','Days'],(d.rows||[]).map(r=>{const s=STATE[r.state]||[r.state,''];return[r.name,el('span','state '+s[1],s[0]),r.why,r.trades?amt(r.netInr):'—',r.trades,r.days]}),'Nothing recorded yet.'));
  const ot=d.optionTest;
  if(ot&&ot.rows){const run=el('button',null,ot.running?'Testing…':'Test again now');run.type='button';run.disabled=!!ot.running;
   run.onclick=async()=>{run.disabled=true;run.textContent='Starting…';let ok=false;try{const r=await fetch('/api/v1/strategy/option-test',{method:'POST'});ok=r.ok&&(await r.json()).started}catch(e){}run.textContent=ok?'Testing…':'Could not start: log in to Upstox and wait for the strategy finder'};
   proofBox.append(el('h2','second','Fixed rules on past option prices'),el('p','viewlead',`Each rule's signals of the last six months, bought as one lot at the prices the option really had, after charges and a small allowance for bid and ask. A rule that lost money here over ${ot.minTrades} trades or more cannot order by itself.`),
    table(['Rule','Status','Result for one lot','Trades priced','Won','Worst fall'],ot.rows.map(r=>{const ok=r.state==='DONE';return[r.rule+' on '+r.symbol,ok?el('span','state '+(r.priced<ot.minTrades?'wait':r.netInr>0?'ok':'bad'),r.priced<ot.minTrades?'Too few':r.netInr>0?'Made money':'Lost money'):r.note,ok?amt(r.netInr):'—',ok?r.priced+' of '+r.signals:'—',ok?r.wins:'—',ok?inr(r.drawdownInr):'—']}),ot.running?'Testing now.':'Runs by itself after login, once the strategy finder has chosen a rule.'),
    el('p','viewlead',ot.running&&ot.progress?ot.progress:''),run)}
  if((d.waiting||[]).length)proofBox.append(el('h3',null,'Levels the AI scalper is waiting for'),table(['Index','Would buy','At','Until'],d.waiting.map(w=>[w.symbol,w.direction==='PUT'?'A put':'A call',num(w.level),hm(w.until)]),''));
 }
 function paintFacts(){const f=fwdData||{},cols=['','Trades','Won money','Result after charges'];
  const rows=l=>(l||[]).map(x=>[NAMES[x.name]||x.name,x.trades,x.verified?`${x.netWins} of ${x.verified}`:'—',x.verified?amt(x.netInr):'—']);
  facts.replaceChildren(el('h2',null,'What works for the AI scalper'),el('p','viewlead','Results as live trading would have closed them: the option\'s own stop and target count, and trades closed on an old price are left out.'));
  for(const [t,k] of [['By index','scalperByIndex'],['By kind of market','scalperByRegime'],['By kind of trade','scalperBySetup'],['By version','scalperByVersion']])facts.append(el('h3',null,t),table(cols,rows(f[k]),'No finished trades yet.'));
  facts.append(el('h3',null,'How right it is when it says it is sure'),table(['It said','Trades','It claimed','It won'],(f.confidence||[]).map(x=>[x.band,x.trades,Math.round(x.claimedPct)+'%',Math.round(x.wonPct)+'%']),'Starts with trades taken from this version on.'));
  const w=whatIf;
  if(w){facts.append(el('h3',null,'What if the settings were stricter?'));
   if(!(w.rows||[]).length)facts.append(el('p','none',`Needs ${w.needed} finished trades; ${w.trades} so far.`));
   else facts.append(el('p','viewlead','The same trades, keeping only those that would have passed. Trust a row only when it still has 20 trades or more.'),table(['Setting','Value','Trades left','Result after charges','Per trade'],w.rows.map(x=>[x.setting,x.value,x.trades,x.trades?amt(x.netInr):'—',x.trades?amt(x.perTradeInr):'—']),''))}
  if((f.byExpiryDay||[]).length)facts.append(el('h3',null,'Expiry day against other days, all strategies'),table(cols,rows(f.byExpiryDay),''));
 }
 const NAMES={TREND_UP:'Rising',TREND_DOWN:'Falling',SIDEWAYS:'Sideways',MIXED:'Mixed',BREAKOUT_TRANSITION:'Starting to move',HIGH_VOLATILITY:'Wild',LOW_VOLATILITY:'Barely moving',RECLAIM:'Call after a failed fall',REJECTION:'Put after a failed rise'};
 function paintAi(l){if(!l)return;const bad=l.filter(x=>x.lastProblem);
  aiBox.replaceChildren(el('h2',null,'How Claude is answering today'),el('p','viewlead','"Cut off" means it ran out of room before it finished. It should stay at 0.'),
   table(['Work','Model','Thinking','Asked','Answered','Cut off','Average time'],l.map(x=>[x.job,x.model,x.effort||'—',x.asked,x.answered,x.cutOff?el('b','down',x.cutOff):0,x.avgSeconds==null?'—':x.avgSeconds+' s']),''));
  if(bad.length){const u=el('ul','found');bad.forEach(x=>u.append(el('li',null,x.job+': '+x.lastProblem)));aiBox.append(el('h3',null,'Last problem'),u)}
 }
 /* the free scalper that runs on fixed Java rules: how far its learning is, and what stopped it */
 /* the two paper scalpers side by side: the same rules, one of them also asks order flow */
 let duoSig='';duoBox.hidden=true;
 function paintDuo(d){const t=d&&d.flowTest;if(!t)return;const sig=JSON.stringify(t);if(sig===duoSig)return;duoSig=sig;duoBox.hidden=false;
  const a=t.normal||{},b=t.flow||{},y=t.today||{},r=v=>v==null?'–':(v>0?'+':v<0?'−':'')+Math.abs(v).toFixed(2)+' of the risk',inr=v=>v==null?'–':signed(v);
  const text={RESEARCH_ONLY:'Descriptive comparison only; opportunities are not paired.',EARLY:`Too early to judge. Both need ${t.needed} finished trades; the first has ${a.trades||0}, the second ${b.trades||0}.`,UNCLEAR:'No clear difference so far.',BETTER:'The order-flow rule is clearly doing better so far.',WORSE:'The order-flow rule is clearly doing worse so far.'}[t.verdict]||'';
  const seen=y.setups?`Today the second one found ${y.setups} setups: ${y.taken||0} taken, ${y.refused||0} left out because order flow disagreed${y.unknown?`, ${y.unknown} because order flow was not known`:''}${y.other?`, ${y.other} for other reasons`:''}.`:'The second one has found no setup yet today.';
  const l=(t.recent||[]).map(x=>[tradeName(x.symbol),x.outcome,x.agree==null?'–':Math.round(x.agree*100)+'% agreed',inr(x.netInr)]);
  duoBox.replaceChildren(...[el('h2',null,'Two paper scalpers, side by side'),el('p','viewlead','Both use the same setups, stops and targets. The second takes a trade only when at least 4 order-flow signs agree. Both on paper only, results after charges.'),
   table(['','Finished','Won','Total','Per trade','Average result'],[['Normal scalper',String(a.trades||0),String(a.won||0),inr(a.trades?a.netInr:null),inr(a.perTradeInr),r(a.perTradeR)],['With order flow',String(b.trades||0),String(b.won||0),inr(b.trades?b.netInr:null),inr(b.perTradeInr),r(b.perTradeR)]],''),
   el('p','msub',el('b',null,text),t.since?' Counted since '+new Date(t.since+'T00:00:00').toLocaleDateString('en-IN',{day:'numeric',month:'short'})+' for both.':'',t.overBudget?` ${t.overBudget} trades are left out because one lot was above your risk limit.`:''),el('p','msub',seen+(y.last?' Latest: '+y.last+'.':'')),
   table(['Metric','Normal','Order flow'],[['Profit factor',a.profitFactor??'–',b.profitFactor??'–'],['Max drawdown',inr(a.maxDrawdownInr),inr(b.maxDrawdownInr)],['Win %',a.winPct==null?'–':a.winPct.toFixed(1),b.winPct==null?'–':b.winPct.toFixed(1)],['Holding minutes',a.holdingMinutes==null?'–':a.holdingMinutes.toFixed(1),b.holdingMinutes==null?'–':b.holdingMinutes.toFixed(1)]],''),
   table(['Rejection reason','Count'],Object.entries(y).filter(([k])=>k.startsWith('reason:')).map(([k,v])=>[k.slice(7),String(v)]),''),
   t.research?el('h3',null,'Paired filter research (same simulated fill)'):null,
   t.research?table(['Pairs','Accepted','Baseline R','Filtered R','Avoided loss R','Missed gain R'],[[t.research.pairs,t.research.accepted,r(t.research.baselineR),r(t.research.filteredR),r(t.research.avoidedLossR),r(t.research.missedGainR)]],''):null,
   t.research?table(['Independent strategy / index','Verified trades','Mean R','Net R','Drawdown R','Loss streak'],Object.entries(t.research.strategies||{}).map(([k,v])=>[k,String(v.trades),r(v.meanR),r(v.netR),r(v.drawdownR),String(v.lossStreak)]),''):null,
   (t.open||[]).length?el('p','msub','Open now: '+t.open.map(x=>tradeName(x.symbol)).join(', ')):null,
   l.length?el('h3',null,'Its last trades'):null,l.length?table(['Contract','Ended by','Order flow','Result'],l,''):null].filter(Boolean))}
 let localSig='';localBox.hidden=true;
 function paintLocal(d){if(!d||!('tradesNeeded' in d))return;const sig=JSON.stringify([d.exportedTrades,d.tradingDays,d.status,d.drift,d.skippedOpportunities,d.warnings,d.orders,d.comparison,d.lastError,d.automation,d.trainingJobs]);if(sig===localSig)return;localSig=sig;localBox.hidden=false;
  const buy=(d.orders&&d.orders.buy)||{},dr=d.drift||{},cmp=d.comparison||{},line=(k,v,small)=>[k,el('div',null,el('b',null,v),small?el('small',null,small):null)];
  const state={NO_MODEL:'No model yet',LEARNING:'Too few trades to judge it',OK:'Working as expected',WATCH:'Looks worse than before',OFF:'Switched off, rules only'}[dr.state]||'—';
  const rows=[line('Paper trades to learn from',`${d.exportedTrades||0} of ${d.tradesNeeded}`,`on ${d.tradingDays||0} of ${d.daysNeeded} trading days`),
   line('Left-out trades followed',String(d.skippedOpportunities||0),'What the skipped setups would have made. Kept apart, never counted as proof.'),
   line('Trained model',d.modelLoaded?d.version:'None, fixed rules decide',d.lastError||'A model is used only after you approve it yourself.'),
   line('Is the model still good?',state,(dr.why||[]).join('. ')),
   line('Real orders',buy.orders?`${buy.filled} of ${buy.orders} buys filled`:'None yet',buy.avgSlipPct!=null?`${Math.abs(buy.avgSlipPct).toFixed(2)}% ${buy.avgSlipPct>0?'worse':'better'} than planned on average`:'')];
  if(d.automation)rows.push(line("Automatic ML",d.automation.state,d.automation.note||d.automation.lastRun));
  for(const [name,j] of Object.entries(d.trainingJobs?.jobs||{}))rows.push(line(name,`${j.state}: ${j.trades??0}/${j.needed} trades`,`${j.days??0}/${j.daysNeeded} days; ${j.note||j.lastSuccess||""}`));
  if(cmp.pairs)rows.push(line('Against Claude',`local ${signed(cmp.localInr)}, Claude ${signed(cmp.claudeInr)}`,`on ${cmp.pairs} shared looks`));
  const w=(d.warnings||[]).slice(0,3);
  localBox.replaceChildren(...[el('h2',null,'Free local scalper'),el('p','viewlead','Fixed rules in the app decide, with no Claude cost and on paper only. It looks after every 1-minute candle.'),table(['What','Now'],rows,''),
   d.orders&&d.orders.blocker?el('p','msub','New automatic orders wait: '+d.orders.blocker):null,
   w.length?el('p','msub','Data problems today: '+w.map(x=>`${hm(x.at)} ${x.symbol}, ${x.why}`).join('; ')):null].filter(Boolean));
 }
 const HELP={HELPS:['Helps','ok'],COSTS:['Costs money','bad'],UNCLEAR:['Not clear','wait'],LEARNING:['Learning','']};
 const DOES={Scout:'Names what to avoid today',Strategist:'Says a rule does not suit today',Hunter:'Picks which setup to look at first','Exit watch':'Says when to leave a trade early'};
 let crewSig='';
 function paintCrew(d){if(!d||!d.agents)return;const sig=JSON.stringify(d.agents);if(sig===crewSig)return;crewSig=sig;
  crewBox.replaceChildren(el('h2',null,'Do the helpers help?'),el('p','viewlead',`Paper trades with a checked option price, after charges. A verdict needs ${d.needed} finished trades, and it is a first check, not proof.`),
   table(['Helper','Verdict','Without its advice','With its advice','Difference','What happens now',''],d.agents.map(a=>{const h=HELP[a.state]||[a.state,''];
    const b=el('button',null,a.on?'Switch off':'Switch on');b.type='button';b.style.whiteSpace='nowrap';b.setAttribute('aria-label',(a.on?'Switch off ':'Switch on ')+a.agent);
    b.onclick=async()=>{b.disabled=true;let r=null;try{const x=await fetch(`/api/v1/brain/agent?name=${encodeURIComponent(a.agent)}&on=${!a.on}`,{method:'POST'});if(x.ok)r=await x.json()}catch(e){}if(r){crewSig='';paintCrew(r)}else{b.disabled=false;b.textContent='Did not work, try again'}};
    const n=a.trades;return[el('div',null,el('b',null,a.agent),el('small',null,DOES[a.agent]||'')),el('div',null,el('span','state '+h[1],h[0]),el('small',null,a.why)),n?amt(a.withoutInr):'—',n?amt(a.withInr):'—',n?amt(a.helpInr):'—',a.now,b]}),''),
   el('p','msub','Scout and Strategist share one question to Claude, so switching off only one of them does not lower the cost.'));
 }
 let whatIf=null;
 const VERDICT={STOP:['Stop it','bad'],WORKING:['Working','ok'],KEEP:['Keep testing','wait'],MORE:['Needs more trades','']};
 function paintPerf(l){if(!l)return;
  const said=l.filter(x=>(x.findings||[]).length);
  perfBox.replaceChildren(el('h2',null,'Stop, keep or wait'),el('p','viewlead','Counted by the app from every paper trade with a checked option price, after charges. It is advice: nothing is switched off from here.'),
   table(['Strategy','Verdict','Why','Result after charges','Charges paid','Trades'],l.map(x=>{const v=VERDICT[x.state]||[x.state,''];return[x.name,el('span','state '+v[1],v[0]),x.why,x.priced?amt(x.netInr):'—',x.priced?inr(x.chargesInr):'—',x.priced+(x.trades>x.priced?' of '+x.trades:'')]}),'No finished trades yet.'));
  if(said.length)perfBox.append(el('h3',null,'What stands out'),...said.map(x=>{const u=el('ul','found');x.findings.forEach(t=>u.append(el('li',null,t)));return el('div','foundbox',el('b',null,x.name),u)}));
 }
 function paintSkips(){const d=skipData||{},v=d.verdicts||{},n=k=>v[k]||0;
  skipBox.replaceChildren(el('h2',null,'If it had not skipped'),el('p','viewlead','Each skip is followed as a pretend trade in the direction the averages pointed, for up to 20 minutes, after charges. It is a yardstick, not a promise.'),
   table(['Skips that','How many','Money'],[['Avoided a loss',n('CORRECT'),n('CORRECT')?el('b','up',inr(d.savedInr)+' saved'):'—'],['Missed a winner',n('MISSED'),n('MISSED')?el('b','down',inr(d.missedInr)+' missed'):'—'],['Made no difference',n('NEUTRAL'),'—'],['Could not be checked (no prices)',n('UNVERIFIED'),'—']],''));
  const m=d.room;if(m){const row=x=>[x.name,x.cases,x.averageRr==null?'—':(Math.floor(x.averageRr*100)/100).toFixed(2),x.finished,x.target,x.stop,x.time,x.netInr==null?'—':amt(x.netInr)],head=n=>[n,'Skipped','Average R:R','Followed to the end','Went past the level to the full target','Hit the stop','Time ran out','Result if taken'];
   skipBox.append(el('h2','roomhead','Is "not enough room" too strict?'),el('p','viewlead','The scalper needs 1.30 points of room for every point of risk. Each skipped trade is followed on paper as if the level had not been there. Many full targets would mean the rule is too strict; many stops mean it is right. The same skip within ten minutes counts once.'),
    table(head('Index'),m.rows.map(row),''),table(head('Reward to risk'),m.bands.map(row),''),el('p','viewlead',m.early?`Too early to judge: ${m.rows[0].finished} of ${m.needed} finished cases. The rule stays as it is until then.`:'Enough cases to look at. The rule is not changed by itself.'))}
 }
 function paintMode(d){if(!d)return;modeNow=d.mode;modeLabel=d.label||'';
  const real=(d.items||[]).some(i=>i.name==='Real orders'&&i.state==='ON');
  modeBtn.dataset.real=String(real);
  modeBtn.textContent=d.mode==='FULL'?'Real orders, fully automatic':d.mode==='SEMI'?'Real orders, you approve':d.mode==='PAPER'?'Paper, no real orders':real?'Real orders on (custom)':'Custom, no real orders';
  modeBtn.title='Change the trading mode'}

 async function slow(){if(document.hidden)return;
  const [f,s,k,m,ap,pf,wi,ah,cr,lo]=await Promise.all([get('/api/v1/strategy/forward'),get('/api/v1/safety'),get('/api/v1/strategy/skips'),get('/api/v1/mode'),get('/api/v1/strategy/approval'),get('/api/v1/strategy/performance'),get('/api/v1/strategy/what-if'),get('/api/v1/ai-trader/health'),get('/api/v1/brain'),get('/api/v1/strategy/local-ml')]);
  if(f)fwdData=f;if(s)safetyData=s;if(k)skipData=k;paintMode(m);
  if(lo&&lo.scalpers)teamData=lo.scalpers;paintNow();paintOpen();paintTeam();paintMoney();paintLooks();paintDone();if(wi)whatIf=wi;paintAi(ah);paintCrew(cr);paintLocal(lo);paintDuo(lo);paintProof(ap);paintPerf(pf);paintFacts();paintSkips();
  offline.hidden=!!(f||s||k||m)}

 let moneySig='';const prev=window.afterUpdate;
 window.afterUpdate=(s,a,ok)=>{if(prev)prev(s,a,ok);S=s||{};A=a||{};auth=!!ok;seen=Date.now();paintNow();paintOpen();paintTeam();const k=[S.netPnlAfterCharges,S.dailyTrades,auth].join();if(k!==moneySig){moneySig=k;paintMoney()}};
 /* the setup and strategy chips used to jump between tabs: send them to the new places */
 new MutationObserver(()=>paintNow()).observe(ticket,{childList:true});
 paintNow();paintOpen();paintMoney();paintLooks();paintDone();fromHash();
 slow();setInterval(slow,5000);document.addEventListener('visibilitychange',()=>{if(!document.hidden)slow()});
 document.documentElement.classList.add('vx-ready');
})();
