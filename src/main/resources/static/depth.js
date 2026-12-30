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
  ['Time stop','If a trade has not worked by this time, it is closed anyway. The paper scalpers have none: they sell at the stop or the target, or at the end of the day.'],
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
 const openToday=el('div','opens'),openAll=el('div','opens'),money=el('section','panel money2'),looks=el('section','panel looks'),team=el('section','panel looks team'),doneBox=el('div','panel'),proofBox=el('div','panel'),facts=el('div','panel'),aiBox=el('div','panel'),crewBox=el('div','panel'),localBox=el('div','panel'),perfBox=el('div','panel'),skipBox=el('div','panel');const market=window.VxMarket,board=window.VxBoard,goods=window.VxCommodity,goodsLab=window.VxCommodityLab,luck=window.VxLuck,ng2=window.VxNatGas2,duoBox=el('div','panel');
 const ticket=$('ticket');

 const crewFrame=el('iframe');crewFrame.title='The crew at work';
 const flowNow=el('section','panel'),flowPast=el('section','panel'),flowHist=el('section','panel'),flowBox=el('div');flowBox.append(flowNow,flowPast,flowHist);
 const trialBox=el('div'),healthBox=el('section','panel');flowBox.classList.add('stackgap');trialBox.classList.add('stackgap');healthBox.style.marginBottom='16px';healthBox.hidden=true;healthBox.setAttribute('role','status');
 const VIEWS={
  today:{label:'Today',nodes:[healthBox,now,ticket,el('div','cols',el('div','col',el('h2','sect','Open trades'),openToday,team,looks),el('div','col side',money))]},
  trades:{label:'Trades',subs:[
   ...(board?[['suggest','Suggestions',[board.sug]],['strategies','By strategy',[board.perf]]]:[]),
   ['open','Open now',[openAll,wrapFold('Full table',panelOf('paperRunRows'))]],
   ['finished','Finished',[doneBox,wrapFold('Full table',secRecent)]],
   ['score','Scoreboard',[duoBox,perfBox,fwd,secBy,facts]],
   ['flow','Order flow',[flowBox]],
   ['tests','Rule tests',[trialBox]],
   ...(luck?[['luck','Luck lab',[luck.node]]]:[]),
   ['proof','Real-money check',[proofBox]],
   ['skips','Skipped',[skipBox,secSkips]],
   ['ideas','Recommendations',[lead('Every idea the agent sent for your approval, and what happened to it.'),panelOf('rows'),panelOf('pnlChart')]]]},
  chart:market?{label:'Market',subs:[['map','Live market',[market.node]],...(board?[['signals','EMA and VWAP',[board.sig]]]:[]),['index','Index chart',[$('chartFrame')]]]}:{label:'Chart',nodes:[$('chartFrame')]},
  ...(goods?{commodity:{label:'Commodity',subs:[['live','Live',[goods.live]],['trades','Paper trades',[goods.trades]],['left','Not traded',[goods.refused]],['results','Results',[goods.results]],...(goodsLab?[['lab','Strategy lab',[goodsLab.lab]],['agents','Agents',[goodsLab.agents]],['past','Past test',[goodsLab.past]],['learn','Learning',[goodsLab.learn]]]:[]),...(ng2?[['ng2','Natural Gas Mini-2',[ng2.node]]]:[])]}}:{}),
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
 const brainSw=el('div','brainsw');brainSw.dataset.providerMarket='index';
 modeBtn.type=exit.type='button';modeBtn.onclick=()=>go('settings','mode');exit.onclick=()=>window.emergencyExit&&emergencyExit();
 exit.title='Ask Upstox to close the agent\'s positions and stop new buys';
 const pend=el('button','pendbar');pend.type='button';pend.hidden=true;pend.onclick=()=>go('today');
 const offline=el('p','offline','The app is not answering. Check that it is still running in IntelliJ.');offline.hidden=true;
 body.append(el('header','head',title,el('div','headright',board?board.bell:null,brainSw,modeBtn,exit)),pend,offline);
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
  if(luck)v==='trades'&&sub==='luck'?luck.start():luck.stop();if(ng2)v==='commodity'&&sub==='ng2'?ng2.start():ng2.stop();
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
 const isCopy=x=>/^(Crew AI (skip|pick|passed over): |Compare: |Order-flow scalp|Lab: Flow research|Lab: Scalp rule sets)/.test(x.strategy||'');
 const crewSaid=x=>[x.crewNote?x.crewNote.split(':')[0]+' said skip':'',x.exitAdvisedInr!=null?'exit watch said leave at '+hm(x.exitAdvisedAt):''].filter(Boolean).join(', ');
 function openList(){
  const paper=((fwdData&&fwdData.recent)||[]).filter(x=>x.status==='OPEN'&&!isCopy(x)).map(x=>({name:tradeName(x.symbol),raw:x.symbol,tag:'Paper',strat:x.strategy+(x.setup==='RECLAIM'?' (reclaim)':''),
   opt:x.entry>0&&!x.sellKey?{in:x.entry,at:x.asTradedKnown?x.asTradedExit:x.liveBid,sold:x.asTradedKnown,stop:x.premiumStop,target:x.premiumTarget,qty:x.quantity}:null,
   stop:x.underlyingStop,target:x.underlyingTarget,entry:x.underlyingEntry,at:x.liveUnderlying,pnl:x.asTradedKnown?x.asTradedPnlInr:x.liveBid>0?x.livePnlInr:null,sold:x.asTradedKnown?`Already sold: the option reached its ${/stop/i.test(x.asTradedOutcome||'')?'stop':'target'} at ${num(x.asTradedExit)}. This result is final; only the index is still followed.`:'',by:x.levelsOnly?null:x.timeStop,free:!!x.levelsOnly,since:x.created,und:x.underlyingSymbol,said:crewSaid(x),why:[x.crewNote,x.exitAdvisedWhy].filter(Boolean).join('. ')}));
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
    const top=el('div','otop',el('div',null,el('strong',null,t.name),el('small',null,[t.strat,'opened '+hm(t.since),t.by?'closes by '+hm(t.by):t.free&&!t.sold?'open until its stop or target':''].filter(Boolean).join(', '))),
     el('div','opnl '+(t.pnl==null?'':tone(t.pnl)),t.pnl==null?'—':signed(t.pnl)));if(t.by&&!t.sold)top.insertBefore(el('div','oclock',el('small',null,'Time left'),clock(t.by,'closing')),top.lastChild);
    const c=el('article','ocard',top,optPrices(t.opt),track(t));c.title=t.raw||'';if(t.sold)c.append(el('p','msub',t.sold));if(t.said){const n=el('p','msub',t.said.replace(/^./,c=>c.toUpperCase()));n.title=t.why;c.append(n)}top.firstChild.firstChild.append(el('span','tag '+(t.tag==='Real'?'real':''),t.tag));box.append(c)}
  }
 }

 /* ---------- money, looks, finished ---------- */
 const closedList=()=>((fwdData&&fwdData.recent)||[]).filter(x=>x.status==='CLOSED'&&x.outcome!=='Not observed'&&!isCopy(x));
 const row=(k,v,cls)=>el('div','mrow',el('span',null,k),el('b',cls||'',v));
 function paintMoney(){
  /* one line for each scalper, with the same numbers as in the list beside it; no total, because two scalpers can buy the same trade */
  const d=(safetyData&&safetyData.dayStop)||{},done=((fwdData&&fwdData.recent)||[]).filter(x=>x.status==='CLOSED'&&day(x.created)===day(Date.now())&&made(x)!=null),other=closedList().filter(x=>done.includes(x)&&!TEAM.some(t=>t[3].test(x.strategy||''))),
   paper=[...TEAM.map(([,name,,re])=>[name,done.filter(x=>re.test(x.strategy||''))]),['Other paper trades',other]].filter(([,l])=>l.length).map(([name,l])=>[name,l.reduce((a,x)=>a+made(x),0),l.length]);
  const lim=Number(d.limit||S.dailyLossLimit||0),lost=Math.max(0,-(Number(d.pnl)||0)),used=lim?Math.min(100,lost/lim*100):0;
  money.replaceChildren(el('h2',null,'Money today'));
  const net=Number(S.netPnlAfterCharges||0);
  money.append(el('div','mbig '+(seen?tone(net):''),seen?signed(net):'—'),el('p','msub','Real trades, after charges'));
  const m=el('div','lossbar');const f=el('span');f.style.width=used+'%';f.dataset.t=used>=50?'high':'';m.append(f);
  money.append(m,el('p','msub',lim?`${inr(lost)} of your ${inr(lim)} daily loss limit used`:'Daily loss limit not loaded yet'));
  const funds=$('availableFunds')?$('availableFunds').textContent.trim():'';
  const lab=(fwdData&&fwdData.labToday)||{};
  money.append(row('Trades used',`${d.trades??S.dailyTrades??0} of ${d.tradeLimit??S.dailyTradeLimit??'—'}`),
   el('h3','moneysub','On paper today'),
   ...(paper.length?paper.map(([name,net,n])=>row(name,`${signed(net)} from ${n}`,tone(net))):[el('p','msub','No finished trade yet.')]),
   lab.purchases?row('Lab rules',`${signed(lab.netInr)} from ${lab.purchases}`,tone(lab.netInr)):'',
   paper.length+(lab.purchases?1:0)>1?el('p','msub moneynote','Do not add these lines: two of them can hold the same trade.'+(lab.purchases&&lab.copies>lab.purchases?` The lab rules made ${lab.copies} test trades, but only ${lab.purchases} different purchases; each counts once.`:'')):'',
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
 const FLOWWHY={NO_FLOW:'order flow is not known',NO_FUTURE:'the index future was not found',STALE_FUTURE:'the price of the index future is too old',STALE_BOOK:'the order book is too old',NO_FEED:'no prices of the index future have come in yet',STALE_FEED:'the last trade update of the index future is too old',WARMING_UP:'it needs three minutes of prices without a break first',LOW_RECENT_VOLUME:'too little was traded in the last minutes',FEW_SAMPLES:'too few trades were seen in the last minutes',LOW_CLASSIFICATION:'for too much of the volume it is not clear who bought or sold',INSUFFICIENT_DATA:'the future has too few candles today',INSUFFICIENT_PRICE_MOVEMENT:'the index future hardly moves',INVALID_CANDLE:'a candle of the index future is broken',INVALID_VOLUME:'a candle of the index future is broken',LINE_DOWN:'the price line to Upstox is down',RECOVERING:'the price line broke and three minutes of new prices are needed',QUIET_FEED:'the index future is quiet, no update for a moment',QUIET_FUTURE:'the index future is quiet, no update for a moment',STALE_TRADES:'the last trade with a known buyer or seller is too old',DELTA_5M_UNKNOWN:'buying and selling of the last five minutes is not known',DELTA_5M_NOT_CONFIRMING:'the last five minutes do not point the same way',INDEX_NOT_MOVING:'signs agree, but the index is not moving that way',INSUFFICIENT_HISTORY:'too few looks so far',NO_DEPTH:'the order book of the option is missing',STALE_DEPTH:'the order book of the option is too old',DEPTH_TIME_MISMATCH:'price and order book are not of the same moment',TRADE_TIME_MISMATCH:'the time of the last trade does not fit the quote',DEPTH_PRICE_MISMATCH:'the order book shows other best prices than the quote',NO_OPTION_PRICE:'no usable option price',NO_INDEX_PRICE:'no current price of the index',CHECKS_TOO_SLOW:'the last checks took too long',NO_PATTERN:'no pattern found',WAITING_FOR_A_LEVEL:'waiting for price to reach a level',NO_DECISION:'the rules gave no answer',NO_OPTION_QUOTES:'no usable option prices',NO_OPTION_HISTORY:'option prices were not collected long enough',NO_INDEX_CANDLES:'the index has no candles yet',NO_PICTURE:'too few candles for a picture of the market',ODD_MARKET_DATA:'the market data looked wrong',PROGRAM_ERROR:'an error in the program',NO_ZONES:'the buy and sell zones are not known',INVALID_RISK:'no sensible stop',INVALID_RISK_ON_EXPIRY_DAY:'no sensible stop, or too few signs for expiry day',NO_SUITABLE_OPTION:'no suitable option',EXPIRY_NEEDS_FOUR:'on expiry day four signs are needed',ALREADY_IN_A_TRADE:'already in a trade',DAILY_LIMIT:'the trades for today are used up',DELTA_UNKNOWN:'buying and selling of the last minute is not known',DELTA_NOT_CONFIRMING:'the last minute does not point the same way',DELTA_5M_AGAINST:'the last five minutes point the other way',NO_FUTURE_CANDLES:'the future has no candles yet',STALE_FUTURE_CANDLES:'the candles of the future are too old',ZERO_VOLUME_CANDLES:'the index future trades too little',LOW_FUTURES_VOLUME:'the index future trades too little',MISSING_CANDLES:'candles of the index future are missing',INSUFFICIENT_FLOW_GROUPS:'too few kinds of signs agree'};
 const NOTYET={VWAP_UNKNOWN:'the average price is not known',VWAP_STALE:'the average price is too old',AGAINST_VWAP:'price is on the other side of the average price',NO_SETUP:'no setup',CHOPPY:'price keeps crossing the average price'};
 const TEAM=[['NORMAL','Normal scalper','Paper',/^AI scalp( \(too big\))?$/],['FLOW','Order-flow scalper','Paper',/^Order-flow scalp/],['VWAP','VWAP test','Test',/^Lab: VWAP/],['EMA','EMA crossover test','Test',/^Lab: EMA/],['CROSS','Golden / Death Cross test','Test',/^Lab: Golden/]];
 let teamData=null,teamSig='';
 function paintTeam(){
  const u=A.universe||{},on=!!(u.regularSession&&u.connected&&A.running),recent=((fwdData&&fwdData.recent)||[]).filter(x=>day(x.created)===day(Date.now())),sig=JSON.stringify([!!seen,on,u.regularSession,teamData,recent.map(x=>[x.id,x.status,made(x),x.asTradedKnown]),((skipData&&skipData.recent)||[])[0]]);
  if(sig===teamSig)return;teamSig=sig;const ul=el('ul','teamlist');
  for(const [id,name,tag,re] of TEAM){
   const d=(teamData||[]).find(x=>x.id===id)||{},mine=recent.filter(x=>re.test(x.strategy||'')),open=mine.filter(x=>x.status==='OPEN'),done=mine.filter(x=>x.status==='CLOSED'&&made(x)!=null),net=done.reduce((a,x)=>a+made(x),0),say=el('div','teamsay');let k='idle';
   const at=t=>hm(t)+' ';
   if(open.length){k='trade';for(const x of open)say.append(el('p',null,el('b',null,'In a trade: '),tradeName(x.symbol)+(x.asTradedKnown?', already sold':x.levelsOnly?', until stop or target':', closes in '),x.asTradedKnown||x.levelsOnly?null:clock(x.timeStop,'a moment')))}
   else if(!seen)say.append(el('p',null,'Checking…'));
   else if(!on)say.append(el('p',null,u.regularSession?'Not looking: the agent is stopped or prices are not coming in.':'The market is closed.'));
   else if((d.waiting||[]).length){k='wait';for(const w of d.waiting)say.append(el('p',null,el('b',null,'Waiting: '),`${w.symbol} ${w.direction==='PUT'?'put if it falls to':'call if it rises to'} ${num(w.level)}, `,clock(w.until,'ending'),' left'))}
   else say.append(el('p',null,'Looking for a trade.'));
   let last='';
   if(id==='NORMAL'){const x=((skipData&&skipData.recent)||[]).slice().sort((a,b)=>Date.parse(b.at)-Date.parse(a.at)).find(x=>day(x.at)===day(Date.now())&&/^(SKIP|REJECTED|EXPIRED)$/.test(x.decision));if(x)last=at(x.at)+x.symbol+': '+lookWhy(x)}
   else if(id==='FLOW'){if(d.last)last=(d.at?at(d.at):'')+flowWhy(d.last)}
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
  doneBox.append(el('p','viewlead','Followed on live prices without money, after charges. All of today, and at least the latest 50.'),el('div','scroll',t));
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
 const flowWhy=c=>{const t=String(c||'').replace(/[A-Z][A-Z0-9]*_[A-Z0-9_]+|\bRECOVERING\b/g,x=>FLOWWHY[x]||NOTYET[x]||x.toLowerCase().replace(/_/g,' '));return t.replace(/^./,x=>x.toUpperCase())};
 const STAGE={DATA:'Data',SETUP:'Setup',SIGNS:'Signs',RETRY:'Waiting for data',ENTRY:'Safety check',FINAL:'Last look',ERROR:'Program error'};
 const secs=v=>v==null?'none':v<90?v+' s':Math.round(v/60)+' min';
 /* the order-flow page: is the data good, what does each rule do, and why was there no trade */
 const pct=v=>v==null?'–':Math.round(v*100)+'%',sgn=v=>v==null?'not known':(v>0?'+':v<0?'−':'')+Math.abs(Math.round(v*100))+'%',rr=v=>v==null?'–':(v>0?'+':v<0?'−':'')+Math.abs(v).toFixed(2),cnt=v=>Math.round(v||0).toLocaleString('en-IN');
 window.VxFlowWhy=flowWhy; /* the Crew page uses the same plain words */
 const when=t=>t?hm(t):'–',reason=c=>flowWhy(c).replace(/#/g,'…').replace(/^No setup: no setup$/i,'No setup');
 function flowLine(f){if(!f||!('up' in f))return[];const b=f.break||{},ok=f.up&&!b.down;
  return[el('h3',null,'Price line to Upstox'),table(['Now','Last lost','Back at','Lost today','Last break of the numbers','What it was'],[[ok?'Connected':f.up?'Connected, waiting for the first price':'Not connected',when(f.downAt),when(f.upAt),String(f.drops||0),b.from?`${when(b.from)}, ${b.seconds} s`:'None today',b.from?(b.cut?'Connection lost':'Connected, but no prices'):'–']],''),
   el('p','msub',`A lost connection of ${b.breakSeconds} s or more, or ${b.silentSeconds} s without any price, starts the running numbers again. A quiet index future alone does not.`+(!f.up&&f.why?' Last reason: '+f.why+'.':''))]}
 function flowData(q){if(!(q&&q.length))return[];
  return[el('h3',null,'Is the data good enough now?'),table(['Index','Now','Getting ready','Side known, 5 min','Seen of the day','Trades seen','Volume seen'],q.map(x=>[x.symbol,x.problem?flowWhy(x.problem):'Ready',x.warm>=1&&!x.recovering?'Done':`${x.recovering?'After a break':'First start'}: ${Math.min(x.needWarm,x.warmSeconds)} of ${x.needWarm} s`,`${pct(x.classified)}, needs ${pct(x.needClassified)}`,pct(x.session),`${x.samples}, needs ${x.needSamples}`,`${cnt(x.volume)}, needs ${cnt(Math.ceil(x.needVolume))}`]),''),
   table(['Index','Last price','Last known trade','Order book','Candle','Buyers minus sellers, 5 min','Since the start','Signs'],q.map(x=>[x.symbol,secs(x.priceAge),x.needTradeAge?`${secs(x.tradeAge)}, limit ${x.needTradeAge} s`:secs(x.tradeAge),secs(x.bookAge),secs(x.candleAge),sgn(x.rolling),sgn(x.pressure),x.up==null?'5 not available':`${x.up} up, ${x.down} down, ${x.undecided} undecided, ${x.missing} not available`]),'')]}
 let flowSig='',past=null,pastAt=0;const pick={days:'1',rule:'',index:'',stage:''};
 function paintFlow(d){const t=d&&d.flowTest;if(!t)return;const sig=JSON.stringify([t.quality,t.feed,t.rules,t.research,t.today,t.idle,t.exposure,t.records,t.config]);if(sig===flowSig)return;flowSig=sig;const y=t.today||{},q=t.research||{},inr=v=>v==null?'–':signed(v);
  const ends={};for(const e of y.ends||[]){const x=ends[e.rule]=ends[e.rule]||{};x[e.what]=(x[e.what]||0)+e.count}
  const kept={};for(const e of y.retries||[])kept[e.what]=(kept[e.what]||0)+e.count;
  flowNow.replaceChildren(...[el('h2',null,'Order flow'),el('p','viewlead','Buying and selling in the index futures, and the rules that try it on paper. None of them can place a real order.'),t.idle?el('p','msub',el('b',null,'No rule is looking right now: '+t.idle+'.')):null,...flowLine(t.feed),...flowFutures(t.quality),...flowData(t.quality),
   el('h3',null,'Each rule by itself, under the settings of now'),table(['Rule','Finished','Won','Result','Average, share of the risk','Open'],(t.rules||[]).map(x=>[x.rule,String(x.trades),String(x.won),x.trades?inr(x.netInr):'–',rr(x.meanR),String(x.open)]),''),el('p','msub','Do not add these results up. The rules often buy the same option at the same moment, so a sum would count one move several times.'),
   el('h3',null,'Today: how often each rule could look, and how it ended'),table(['Rule','Looks','Data was there','Refused','No data','Signs did not agree','Other reason','Taken'],Object.entries(ends).map(([k,x])=>{const n=(x.TAKEN||0)+(x.NO_DATA||0)+(x.NO_SIGNS||0)+(x.OTHER||0),of=v=>v?`${v} (${v/n<.005?'under 1%':pct(v/n)})`:'0';return[k,String(n),pct(n?1-(x.NO_DATA||0)/n:null),pct(n?1-(x.TAKEN||0)/n:null),of(x.NO_DATA),of(x.NO_SIGNS),of(x.OTHER),of(x.TAKEN)]}),'No looks yet today.'),
   el('p','msub',`Signals that waited for data today: ${kept.KEPT||0} kept, asked again ${kept.ASKED_AGAIN||0} times, ${kept.RECOVERED||0} went on, ${kept.EXPIRED||0} ran out of time, ${kept.INVALID||0} were no longer valid.`),
   q.compare?el('h3',null,'All rules on the same setups'+(q.from?`, ${dmy(q.from)} to ${dmy(q.to)}`:'')):null,
   q.compare?table(['Rule','Setups','No data','Signs said no','Taken','Won','Result','Losses avoided','Wins missed'],q.compare.map(x=>[x.name,String(x.setups),String(x.noData),String(x.refused),String(x.taken),String(x.won),rr(x.netR),rr(x.avoidedLossR),`${rr(x.missedGainR)} in ${x.missedWins}`]),''):null,
   q.compare?el('p','msub',(q.pairs?`Order flow was known for ${q.pairs-q.unknown} of ${q.pairs} setups (${Math.round(q.availablePct)}%). `:'No finished setup yet. ')+'Results are counted in shares of the money at risk. A setup without data counts as not taken, because the rule really would have missed it.'):null,
   q.compare&&q.unknown?el('h3',null,'The same, only where order flow was known'):null,
   q.compare&&q.unknown?table(['Rule','Setups','Every setup made','The rule made','Losses avoided','Wins missed'],q.compare.slice(1).map(x=>[x.name,String(x.known),rr(x.knownEverySetupR),rr(x.netR),rr(x.knownAvoidedLossR),rr(x.knownMissedGainR)]),''):null,
   q.own?el('p','msub',q.own.map(x=>`${x.name}: ${x.setups} own trades, ${x.alsoStrict} of them also passed 4 of 5`+(x.degraded?`, ${x.degraded} without the five-minute check`:'')).join('. ')+'.'):null,
   q.purchase?el('h3',null,'Buying from the whole order book, against the best price only'):null,
   q.purchase?table(['Same signal, both bought','Whole book made','Best price made','Only whole book bought','It made','Only best price bought'],[[String(q.purchase.both),rr(q.purchase.bookR),rr(q.purchase.bestR),String(q.purchase.onlyBook),rr(q.purchase.onlyBookR),String(q.purchase.onlyBest)]],''):null,
   q.purchase&&t.fill?el('p','msub',`The test may use ${t.fill.levels} levels and pay at most ${t.fill.slipPct}% more than the best price, for the full quantity or not at all. Every other rule needs the full quantity at the best price.`):null,
   ...flowStake(t.exposure),
   Object.keys(q.strategies||{}).length?el('h3',null,'Own trades by index'):null,Object.keys(q.strategies||{}).length?table(['Rule and index','Trades','Average','Result','Worst fall','Losses in a row'],Object.entries(q.strategies).map(([k,v])=>[k.replace(/^Lab: Flow research /,'').replace(/_/g,' ').toLowerCase(),String(v.trades),rr(v.meanR),rr(v.netR),rr(-v.drawdownR),String(v.lossStreak)]),''):null].filter(Boolean));paintHist(t);if(!flowBox.closest('[hidden]'))readPast()}
 const FUT={LIVE:'Prices come in',QUIET:'Quiet, no trades for a moment',UNCLEAR:'No prices for a minute, no trades seen either',LOST:'Broken: trades take place, no prices come in',LINE_DOWN:'The whole line is down',NO_CONTRACT:'No contract found'};
 const dmy=v=>new Date(v+'T00:00:00').toLocaleDateString('en-IN',{day:'numeric',month:'short'});
 function flowFutures(q){const l=(q||[]).filter(x=>x.health&&x.health.state);if(!l.length)return[];return[el('h3',null,'Price stream of each index future'),table(['Index','Now','Last price','Asked again today','Last asked','Came back','Last back at'],l.map(x=>{const h=x.health;return[x.symbol,FUT[h.state]+(h.needsHelp?'. Asked three times or more: restart the app if it stays so':h.sendFailed?'. The request could not be sent':''),when(h.lastTick),String(h.asked),when(h.askedAt),String(h.recovered),when(h.recoveredAt)]}),'')]}
 function flowStake(x){if(!x||!x.total)return[];const m=v=>'₹'+cnt(v),row=([k,v])=>[k,String(v.trades),m(v.money),m(v.risk)],n=x.total.trades;return[el('h3',null,'What the open paper trades have at stake'),n?table(['Strategy','Open','Money tied up','Lost if every stop is hit'],[...Object.entries(x.strategies).map(row),['All together',String(n),m(x.total.money),m(x.total.risk)]],''):el('p','msub','No open paper trades.'),n?table(['Index and direction','Open','Money tied up','Lost if every stop is hit'],Object.entries(x.sides).map(row),''):null,n?el('p','msub',`Your capital setting is ${m(x.capital)}`+(x.paperCapital?`, the paper limit for one trade ${m(x.paperCapital)}`:'')+'. All tests together may be above it, because each one is followed as if it were alone.'+(x.sameOption?` Options held by more than one strategy: ${x.sameOption}.`:'')+(x.notCounted?` ${x.notCounted} trades without a clear stop are not in here.`:'')):null].filter(Boolean)}
 function paintHist(t){const l=t.records||[],c=t.configs||{};flowHist.replaceChildren(...[el('h2',null,'Earlier results, kept apart'),el('p','viewlead','One line for each rule, version and set of settings, with its own dates. Lines with other settings cannot be compared or added.'),table(['Rule','Version','Settings','From','To','Trades','Won','Result','Average, share of the risk'],l.map(x=>[x.rule,x.version||'–',x.config===t.config?x.config+' (now)':x.config,x.from?dmy(x.from):'–',x.to?dmy(x.to):'–',String(x.trades),String(x.won),signed(x.netInr),rr(x.meanR)]),'No finished order-flow trades yet.'),
  Object.keys(c).length?el('details',null,el('summary',null,'What each set of settings means'),table(['Settings','First day','Last day','Values'],Object.entries(c).map(([k,v])=>[k,dmy(v.from),dmy(v.to),v.settings]),'')):null].filter(Boolean))}
 async function readPast(force){if(!force&&Date.now()-pastAt<60000)return;pastAt=Date.now();const x=await get('/api/v1/autonomy/flow-history?days='+pick.days);if(x){past=x;paintPast()}}
 function paintPast(){if(!past)return;const uniq=k=>[...new Set((past.refused||[]).map(x=>x[k]))].sort(),drop=(k,label,opts)=>{const w=el('label','bdpick'),sel=el('select');w.append(el('span',null,label),sel);for(const [v,t] of opts){const o=el('option',null,t);o.value=v;sel.append(o)}sel.value=pick[k];if(sel.value!==pick[k]){pick[k]=opts[0][0];sel.value=pick[k]}sel.onchange=()=>{pick[k]=sel.value;k==='days'?readPast(true):paintPast()};return w};
  const f=el('div','bdfilters');f.append(drop('days','Days',[['1','Today'],['7','7 days'],['30','30 days'],[String(past.keepDays),`All (${past.keepDays} days)`]].filter((x,i,a)=>a.findIndex(y=>y[0]===x[0])===i)),drop('rule','Rule',[['','All rules'],...uniq('rule').map(x=>[x,x])]),drop('index','Index',[['','All'],...uniq('index').map(x=>[x,x])]),drop('stage','Stage',[['','All'],...uniq('stage').map(x=>[x,STAGE[x]||x])]));
  const rows=(past.refused||[]).filter(x=>(!pick.rule||x.rule===pick.rule)&&(!pick.index||x.index===pick.index)&&(!pick.stage||x.stage===pick.stage)),dd=v=>new Date(v+'T00:00:00').toLocaleDateString('en-IN',{day:'numeric',month:'short'});
  flowPast.replaceChildren(el('h2',null,'Why there was no trade'),el('p','viewlead',`Counted per day and kept for ${past.keepDays} days, also when the app is restarted.`),f,table(['Date','Stage','Rule','Index','Reason','Times','Last time it was','It needs'],rows.slice(0,60).map(x=>[dd(x.day),STAGE[x.stage]||x.stage,x.rule,x.index,reason(x.why),String(x.count),x.seen||'–',x.need||'–']),'Nothing was refused in this time.'),...(rows.length>60?[el('p','msub',`The 60 most frequent of ${rows.length} are shown. Choose a rule, index or stage to see the others.`)]:[]))}
 let duoSig='';duoBox.hidden=true;
 function paintDuo(d){const t=d&&d.flowTest;if(!t)return;const sig=JSON.stringify(t);if(sig===duoSig)return;duoSig=sig;duoBox.hidden=false;
  const a=t.normal||{},b=t.flow||{},y=t.today||{},r=v=>v==null?'–':(v>0?'+':v<0?'−':'')+Math.abs(v).toFixed(2)+' of the risk',inr=v=>v==null?'–':signed(v);
  const text={RESEARCH_ONLY:'Descriptive comparison only; opportunities are not paired.',EARLY:`Too early to judge. Both need ${t.needed} finished trades; the first has ${a.trades||0}, the second ${b.trades||0}.`,UNCLEAR:'No clear difference so far.',BETTER:'The order-flow rule is clearly doing better so far.',WORSE:'The order-flow rule is clearly doing worse so far.'}[t.verdict]||'';
  const seen=y.setups?`Today the second one found ${y.setups} setups: ${y.taken||0} taken, ${y.refused||0} left out because order flow disagreed${y.unknown?`, ${y.unknown} because the data did not come in time`:''}${y.other?`, ${y.other} for other reasons`:''}.`:'The second one has found no setup yet today.';
  const l=(t.recent||[]).map(x=>[tradeName(x.symbol),x.outcome,x.agree==null?'–':Math.round(x.agree*100)+'% agreed',inr(x.netInr)]);
  duoBox.replaceChildren(...[el('h2',null,'Two paper scalpers, side by side'),el('p','viewlead','Both use the same setups, stops and targets. The second takes a trade only when at least 4 order-flow signs agree. Both on paper only, results after charges.'),
   table(['','Finished','Won','Total','Per trade','Average result'],[['Normal scalper',String(a.trades||0),String(a.won||0),inr(a.trades?a.netInr:null),inr(a.perTradeInr),r(a.perTradeR)],['With order flow',String(b.trades||0),String(b.won||0),inr(b.trades?b.netInr:null),inr(b.perTradeInr),r(b.perTradeR)]],''),
   el('p','msub',el('b',null,text),t.since?' Counted since '+new Date(t.since+'T00:00:00').toLocaleDateString('en-IN',{day:'numeric',month:'short'})+' for both.':'',t.overBudget?` ${t.overBudget} trades are left out because one lot was above your risk limit.`:''),el('p','msub',seen+(y.last?' Latest: '+flowWhy(y.last)+'.':'')),
   table(['Metric','Normal','Order flow'],[['Profit factor',a.profitFactor??'–',b.profitFactor??'–'],['Max drawdown',inr(a.maxDrawdownInr),inr(b.maxDrawdownInr)],['Win %',a.winPct==null?'–':a.winPct.toFixed(1),b.winPct==null?'–':b.winPct.toFixed(1)],['Holding minutes',a.holdingMinutes==null?'–':a.holdingMinutes.toFixed(1),b.holdingMinutes==null?'–':b.holdingMinutes.toFixed(1)]],''),
   el('p','msub','Whether the data is good enough, the other order-flow rules and the reasons for trades that were left out are under Trades, Order flow.'),
   (t.open||[]).length?el('p','msub','Open now: '+t.open.map(x=>tradeName(x.symbol)).join(', ')):null,
   l.length?el('h3',null,'Its last trades'):null,l.length?table(['Contract','Ended by','Order flow','Result'],l,''):null].filter(Boolean))}
 /* sets of scalper rules, exit rules and lessons, each on the same trades; and whether everything that must run does run */
 let trialSig='',healthSig='';
 const PARTS={'Paper exits':'Stops and targets of paper trades','Broker exits':'Stops and targets of real positions','Exit watch':'Exit watch','Executioner':'Trailing stop','Lessons':'Lessons','Scalper':'Scalper','Rule tests':'Rule tests'},HSTATE={OK:'Running',FAILING:'Error',LATE:'Has not run for too long'};
 function paintHealth(l){const bad=(l||[]).filter(x=>x.state!=='OK'),sig=JSON.stringify(bad.map(x=>[x.part,x.state,x.failuresToday,x.reason]));if(sig===healthSig)return;healthSig=sig;healthBox.hidden=!bad.length;if(!bad.length)return;
  healthBox.replaceChildren(el('h2',null,'Something is not running as it should'),...bad.map(x=>el('p','msub',el('b',null,(PARTS[x.part]||x.part)+': '),HSTATE[x.state]+(x.failingSince?' since '+hm(x.failingSince):x.lastOk?', last good pass at '+hm(x.lastOk):'')+(x.state==='FAILING'?`. ${x.failuresToday} today, last at ${x.instrument==='-'?'the whole pass':x.instrument}: ${x.reason}`:'')+'.')),el('p','msub','The app keeps trying by itself. If this stays, restart it and check your open positions in Upstox.'))}
 function paintTrials(d){if(!d||!d.ruleTrial)return;paintHealth(d.runHealth);const sig=JSON.stringify([d.ruleTrial,d.exitTrial,d.lessonGroups,d.lessonCompare,(d.runHealth||[]).map(x=>[x.part,x.state,x.failuresToday])]);if(sig===trialSig)return;trialSig=sig;
  const r=d.ruleTrial,x=d.exitTrial||{rows:[]},L=d.lessonLimits||{},ex=x.excursion,two=v=>v==null?'–':v.toFixed(2),g=d.lessonGroups||[],LV={WARN:'Warning',PENALTY:'Lower rank',BLOCK:'Blocked'};
  const panel=(...n)=>{const s=el('section','panel');s.append(...n.filter(Boolean));return s},few=(t,n)=>t<n;
  trialBox.replaceChildren(
   panel(el('h2',null,'Scalper rules on the same setups'),el('p','viewlead','Every rule set chooses and is checked by itself, the old one by its old checks. Sets that choose the same trade share one paper purchase. Results are shares of the money at risk, after charges.'),
    table(['Rule set','Bought','Won','Average','Won per 1 lost','False breaks','Worst fall','Losses avoided','Wins missed','Average, later trades'],r.rows.map(m=>[m.name,`${m.trades} of ${m.setups}`,String(m.won),rr(m.meanR),two(m.profitFactor),m.falseBreakPct==null?'–':`${Math.round(m.falseBreakPct)}% of ${m.breaks}`,rr(-m.drawdownR),rr(m.avoidedLossR),`${rr(m.missedGainR)} in ${m.missedWins}`,`${rr(m.laterMeanR)} (${m.laterTrades})`]),''),
    el('p','msub',r.enough?'A set is only better when its average is better on the later trades too. The app never switches by itself.':`Too early to judge: ${r.setups} of ${r.needed} setups on ${r.days} of ${r.neededDays} days.`),
    (r.today||[]).some(t=>t.wanted)?el('p','msub','Today, each set by its own entry check. '+r.today.map(t=>`${t.name}: ${t.wanted} wanted, ${t.refused} stopped`).join('; ')+'.'):null),
   panel(el('h2',null,'Exit rules on the same trades'),el('p','viewlead','The same purchases, closed by different stop rules. Breakeven here includes charges, the bid-ask gap and slippage. Targets are the same for all.'),
    few(x.trades,1)?el('p','msub','No finished trades yet.'):table(['Exit rule','Trades','Won','Average','Better than no trailing by','Won per 1 lost','Worst fall','First gate'],[x.rows[0],x.rows[1],...x.rows.slice(2).sort((a,b)=>(b.meanR||0)-(a.meanR||0)).slice(0,8)].map(m=>[m.name,String(m.trades),String(m.won),rr(m.meanR),m.id==='none'?'–':rr(m.gainR),two(m.profitFactor),rr(-m.drawdownR),m.id==='none'?'–':m.preliminary?'Passed':'Not yet']),''),
    few(x.trades,1)?null:el('p','msub',`The first two lines, then the best 8 of ${x.rows.length-2} on trial. First gate: 20 trades and 0.05 better.`),
    el('p','msub',x.best?`Chosen on the first 60% of the trades: ${x.bestName}. On the later ${x.laterTrades} trades it was ${rr(x.laterGainR)} a trade against the better of the two old ways. ${x.holds?'It holds, so it is worth your decision.':'That is not clear enough.'}`:`A best rule is only chosen after ${x.needed} trades on ${x.neededDays} days; now ${x.trades} on ${x.days||0}.`),
    ex?el('p','msub',`On average the index went ${two(ex.mfeR)} of the risk the right way and ${two(ex.maeR)} against the trade; ${two(ex.givebackR)} was given back from the best moment, and ${Math.round(ex.kept*100)}% of the best moment was kept (${ex.trades} trades).`):null),
   panel(el('h2',null,'Lessons from finished trades'),el('p','viewlead',`From ${L.warnTrades} losing trades a warning, from ${L.penaltyTrades} a lower rank, and a block only from ${L.minTrades} verified trades on ${L.minDays} days when the last ${L.recent} lose too. A block ends after ${L.blockDays} days and is checked again.`),
    table(['Group','State','Trades','Days','Average','Last trades','Ends','Followed meanwhile'],g.map(f=>[`${f.underlying} ${f.direction==='PE'?'put':'call'}, ${f.window}${f.family?', '+f.family.toLowerCase():''}${f.regime?', '+f.regime.toLowerCase().replace(/_/g,' '):''}${f.kind==='rules'?' (fixed rules)':' (scalper)'}`,LV[f.level]+(f.recovering?', on trial again':''),String(f.trades),String(f.days),rr(f.avgR),rr(f.recentR),f.until?new Date(f.until).toLocaleDateString('en-IN',{day:'numeric',month:'short'}):'–',f.until?`${f.seen}${f.seenR==null?'':', average '+rr(f.seenR)}`:'–']),'No losing group right now.'),
    (d.lessonCompare||[]).length&&d.lessonCompare[0].trades?table(['Same trades','Trades','Won','Result','Average','Left out','They made'],d.lessonCompare.map(m=>[m.name,String(m.trades),String(m.won),rr(m.netR),rr(m.meanR),String(m.leftOut),rr(m.leftOutR)]),''):null),
   panel(el('h2',null,'Is everything running?'),table(['Part','State','Last good pass','Errors today','Last error'],(d.runHealth||[]).map(h=>[PARTS[h.part]||h.part,HSTATE[h.state],h.lastOk?hm(h.lastOk):'–',String(h.failuresToday),h.lastFailure?`${hm(h.lastFailure)}, ${h.where}: ${h.reason}`:'–']),'Nothing has reported yet. This fills a few minutes after the start.')))}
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
  if(lo&&lo.scalpers)teamData=lo.scalpers;paintNow();paintOpen();paintTeam();paintMoney();paintLooks();paintDone();if(wi)whatIf=wi;paintAi(ah);paintCrew(cr);paintLocal(lo);paintDuo(lo);paintFlow(lo);paintTrials(lo);paintProof(ap);paintPerf(pf);paintFacts();paintSkips();
  offline.hidden=!!(f||s||k||m)}

 let moneySig='';const prev=window.afterUpdate;
 window.afterUpdate=(s,a,ok)=>{if(prev)prev(s,a,ok);S=s||{};A=a||{};auth=!!ok;seen=Date.now();paintNow();paintOpen();paintTeam();const k=[S.netPnlAfterCharges,S.dailyTrades,auth].join();if(k!==moneySig){moneySig=k;paintMoney()}};
 /* the setup and strategy chips used to jump between tabs: send them to the new places */
 new MutationObserver(()=>paintNow()).observe(ticket,{childList:true});
 paintNow();paintOpen();paintMoney();paintLooks();paintDone();fromHash();
 slow();setInterval(slow,5000);document.addEventListener('visibilitychange',()=>{if(!document.hidden)slow()});
 document.documentElement.classList.add('vx-ready');
})();
