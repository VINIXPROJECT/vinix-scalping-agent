/* Your own agents: fixed rules in the app, no Claude cost. Shows what each one does now, where every look at an index ended, and why.
   View only: it never changes a setting or places an order. */
(()=>{
 const $=id=>document.getElementById(id),host=$('own3d');if(!host||!window.VxScene)return;
 const el=(t,c,...k)=>{const e=document.createElement(t);if(c)e.className=c;for(const x of k)if(x!=null)e.append(x);return e};
 const COL=VxScene.COL,LANE=['Data watcher','Market reader','Setup finder','Option picker','Entry checker','Paper trader'],SIDE=['Flow scalper','VWAP scalper','EMA scalper','Cross scalper','Rule tester'];
 const words=t=>{let f=null;try{f=parent.VxFlowWhy}catch(e){}t=String(t||'');return f?f(t):t.replace(/[A-Z][A-Z0-9]*_[A-Z0-9_]+/g,x=>x.toLowerCase().replace(/_/g,' '))};
 const hm=t=>new Date(t).toLocaleTimeString('en-IN',{hour:'2-digit',minute:'2-digit',hour12:false,timeZone:'Asia/Kolkata'});
 const ago=s=>s==null?'not yet today':s<5?'just now':s<90?s+' s ago':s<5400?Math.round(s/60)+' min ago':Math.round(s/3600)+' h ago';
 const since=t=>Math.max(0,Math.round((Date.now()-skew-Date.parse(t))/1000));
 let D=null,skew=0,picked=null,failed=false,shown=null;

 /* ---------- the scene ---------- */
 const N={},GATE={go:{x:6.7,z:.9,h:1.3,name:'Bought on paper',c:COL.go,n:0},no:{x:6.7,z:-3.2,h:1.3,name:'Stopped',c:COL.no,n:0}};
 LANE.forEach((n,i)=>N[n]={x:-6.3+i*2.1,z:.2,r:.42,kind:i<3?'find':'rules'});SIDE.forEach((n,i)=>N[n]={x:-3.75+i*2.05,z:3.6,r:.32,kind:'desk'});
 N['Level watcher']={x:-5.7,z:-3.5,r:.36,kind:'find'};N['ML trainer']={x:-3,z:-3.5,r:.36,kind:'learn'};N['Lesson keeper']={x:-.2,z:-3.5,r:.36,kind:'learn'};N['Trade keeper']={x:2.7,z:-3.5,r:.42,kind:'rules'};
 const HOME={};for(const k in N)HOME[k]=N[k].kind;
 const STATE={WORKING:'Working',WAITING:'Waiting',RESTING:'Resting',PROBLEM:'Problem'};
 const short=(a,n)=>{if(a.state==='RESTING')return'Resting';let c=words(a.text).replace(/ \(rule score.*$/,'').split(/; |\. /)[0].replace(/\.$/,'');return c.length>58?c.slice(0,56).replace(/\s\S*$/,'')+'…':c};
 const scene=VxScene(host,{nodes:N,gates:GATE,legend:[['find','Finds trades'],['rules','Checks and guards'],['desk','Other paper scalpers'],['learn','Learns']],brain:S=>{
  const {status,bEx,live,calm,start,push,stage}=S,box=S.info;
  const journey=(t,ex)=>{const path=t.steps.map(s=>({n:N[s.agent],name:s.agent,v:s.verdict,text:words(s.text)})).filter(s=>s.n);if(t.result==='WAITING')path.push({n:N['Level watcher'],name:'Level watcher',v:'WAIT',text:'It watches the price every 3 seconds for this level.'});
   return{path,gate:{BOUGHT:'go',STOPPED:'no'}[t.result],title:t.symbol+(t.market?', '+t.market.toLowerCase():''),outcome:({BOUGHT:'',WAITING:'Waits. ',STOPPED:'Stopped at '+t.agent+'. '})[t.result]+words(t.text),ex}};
  function info(){box.replaceChildren();
   if(S.story){box.append(el('b',null,S.story.h),el('p',null,S.story.p));return}
   if(S.sel){const n=N[S.sel];box.append(el('b',null,S.sel),el('span','c3when',(STATE[n.state]||'Waiting').toLowerCase()+(n.seen!=null?', last active '+ago(n.seen):'')),el('p','c3role',n.role),el('p',null,words(n.last)||'Nothing yet today.'));if(n.stopped)box.append(el('p','c3role',`Stopped ${n.stopped} look${n.stopped>1?'s':''} today.`));return}
   const r=D&&!D.idle&&(D.indices||[]).slice().sort((a,b)=>Date.parse(b.at)-Date.parse(a.at))[0];
   if(r)box.append(el('b',null,r.symbol),el('p',null,sentence(r)));
   else box.append(el('b',null,'Click an agent to see what it is doing'),el('p',null,'Every look at an index walks from Data watcher to Paper trader. Each agent can stop it.'))}
  function apply(){
   if(!D)return;const by={};
   for(const a of D.agents){const n=N[a.name];if(!n)continue;by[a.name]=a;n.state=a.state;n.age=a.state==='WORKING'||a.state==='PROBLEM'?0:null;n.kind=a.state==='PROBLEM'?'no':HOME[a.name];n.seen=a.ageSeconds;n.last=a.text;n.role=a.job;n.stopped=a.stopped;
    n.lab.classList.toggle('on',live(n));n.lab.lastChild.textContent=short(a);n.lab.setAttribute('aria-label',a.name+': '+words(a.text))}
   const t=D.today,w=n=>Math.min(1.05,.1+Math.sqrt(n)*.06),R=[],lit=k=>live(N[k]);GATE.go.n=t.bought;GATE.no.n=Object.values(t.stops).reduce((a,b)=>a+b,0);
   for(let i=0;i<LANE.length-1;i++)R.push({a:N[LANE[i]],b:N[LANE[i+1]],w:.2,c:COL[HOME[LANE[i]]],al:lit(LANE[i])?.5:.2,f:lit(LANE[i])?1:0});
   R.push({a:N['Paper trader'],b:GATE.go,w:t.bought?w(t.bought*4):.1,c:COL.go,al:t.bought?.75:.18,f:t.bought&&lit('Paper trader')?1:0});
   for(const k of LANE){const s=t.stops[k];R.push({a:N[k],b:GATE.no,w:s?w(s):.05,c:COL.no,al:s?.5:.1,f:s&&lit(k)?.8:0})}
   for(const k of SIDE){const on=(by[k]?.lines||[]).some(l=>/^In a paper trade/.test(l.text));R.push({a:N[k],b:N['Trade keeper'],w:on?.16:.05,c:COL.desk,al:on?.55:.12,f:on?1:0})}
   R.push({a:N['Level watcher'],b:N['Setup finder'],w:.09,c:COL.find,al:lit('Level watcher')?.6:.17,f:lit('Level watcher')?1:0},{a:N['Lesson keeper'],b:N['Entry checker'],w:.08,c:COL.learn,al:.2,f:0},{a:N['Trade keeper'],b:N['ML trainer'],w:.08,c:COL.learn,al:.2,f:0});
   S.ribbons=R;for(const k in GATE)GATE[k].lab.firstChild.textContent=GATE[k].n;
   const n=D.agents.filter(a=>a.state==='WORKING').length;
   status.textContent=failed?'The app does not answer. Trying again.':D.idle?D.idle:`${n} of ${D.agents.length} working now`;status.dataset.on=String(!failed&&!D.idle);info();S.dirty=true}
  bEx.onclick=()=>{const s=(agent,verdict,text)=>({agent,verdict,text}),a=[s('Data watcher','OK','Prices are fresh.'),s('Market reader','OK','Rising market.')];
   start(journey({symbol:'Example',market:'Rising market',result:'STOPPED',agent:'Option picker',text:'The option price does not rise with the index.',steps:[...a,s('Setup finder','OK','A level broke and the close confirms it.'),s('Option picker','BLOCK','The option price does not rise with the index.')]},true));
   push(journey({symbol:'Example',market:'Rising market',result:'WAITING',agent:'Setup finder',text:'Price is just short of a level.',steps:[...a,s('Setup finder','WAIT','Price is just short of a level.')]},true));
   push(journey({symbol:'Example',market:'Rising market',result:'BOUGHT',agent:'Paper trader',text:'Bought a call on paper',steps:[...a,s('Setup finder','OK','Price dipped to its averages and turned back.'),s('Option picker','OK','Found an option that confirms it.'),s('Entry checker','OK','All checks passed.'),s('Paper trader','OK','Bought a call on paper.')]},true))};
  return{info,apply,add:t=>push(journey(t)),play(t){start(journey(t));stage.scrollIntoView({behavior:calm?'auto':'smooth',block:'nearest'})}}}});

 /* ---------- the panels ---------- */
 const sentence=r=>({STOPPED:'Stopped at '+r.agent+': ',WAITING:'Waits: ',BOUGHT:'',NO_DATA:'Cannot look: ',BUSY:'No new look: ',READY:''})[r.state]+words(r.text).replace(/^No new look: /,'');
 const HEAD={STOPPED:'Stopped','WAITING':'Waiting for a level',BOUGHT:'Bought on paper',NO_DATA:'No usable prices',BUSY:'No new look',READY:'Ready'},TONE={STOPPED:'bad',WAITING:'mid',BOUGHT:'good',NO_DATA:'bad'};
 const keep=(box,sig,draw)=>{if(box._sig===sig)return;box._sig=sig;draw()};
 function rows(){const box=$('ownRows'),L=D.indices||[];
  keep(box,JSON.stringify([D.idle,L.map(r=>[r.symbol,r.state,r.agent,r.text,r.market])]),()=>{
   if(!L.length){box.replaceChildren(el('p','empty',D.idle?D.idle+'. NIFTY, BANKNIFTY and SENSEX appear here once your agents look at them.':'No look yet. The first one comes a few minutes after the start.'));return}
   box.replaceChildren(...L.map(r=>{const end=LANE.indexOf(r.agent),track=el('ol','ownTrack');track.setAttribute('aria-hidden','true');
    LANE.forEach((n,i)=>{const s=r.state==='BUSY'||r.state==='READY'?'':r.state==='BOUGHT'||i<end?'ok':i===end?(r.state==='WAITING'?'wait':'stop'):'',li=el('li',s,el('span',null,n));track.append(li)});
    const when=el('small','ownWhen');when.dataset.at=r.at;
    return el('div','ownRow',el('div','ownIdx',el('b',null,r.symbol),el('small',null,r.market||'')),track,el('div','ownSay',el('p',null,el('span','badge '+(TONE[r.state]||''),HEAD[r.state]),when),el('p','ownText',sentence(r))))}))})}
 function looks(){const box=$('ownLooks'),L=D.trips||[];if(picked&&!L.some(t=>t.id===picked))picked=null;const cur=L.find(t=>t.id===picked)||L[0];
  keep(box,JSON.stringify([cur&&cur.id,L.map(t=>[t.id,t.times])]),()=>{
   if(!L.length){box.replaceChildren(el('div','empty','No look yet today. In market hours a new one comes for each index after every finished 1-minute candle.'));return}
   const y=box.scrollTop;box.replaceChildren(...L.map(t=>{const b=el('button','trace',el('div',null,el('b',null,t.symbol),el('span','badge '+(TONE[t.result]||''),t.result==='STOPPED'?t.agent:HEAD[t.result])),el('small',null,hm(t.first)+(t.times>1?` to ${hm(t.at)}, ${t.times} looks with the same answer`:'')));b.type='button';b.setAttribute('aria-pressed',String(t===cur));b.onclick=()=>{picked=t.id;looks();scene.play(t)};return b}));box.scrollTop=y});
  const why=$('ownWhy');keep(why,JSON.stringify(cur?[cur.id,cur.steps,cur.times]:0),()=>{
   $('ownWhySub').textContent=cur?`${cur.symbol} at ${hm(cur.at)}, ${(cur.market||'').toLowerCase()}`:'Nothing to show yet';
   why.replaceChildren(...(cur?cur.steps:[]).map(s=>{const m=el('span','mark '+({OK:'OK',WAIT:'WARN',BLOCK:'BLOCK'})[s.verdict],({OK:'✓',WAIT:'…',BLOCK:'✕'})[s.verdict]);m.setAttribute('aria-label',({OK:'passed',WAIT:'waits',BLOCK:'stopped'})[s.verdict]);return el('div','check',m,el('span','who',s.agent),el('span','txt',words(s.text)))}))})}
 /* every purchase of today, from the saved trades: a restart of the app does not empty this list */
 const inr=v=>(Math.round(v)>0?'+':Math.round(v)<0?'−':'')+'₹'+Math.abs(Math.round(v)).toLocaleString('en-IN');
 function boughtNow(){const l=(D.today.trades||[]).slice().reverse(),box=$('ownBought');if(!box)return;keep(box,JSON.stringify(l),()=>{const done=l.filter(t=>t.net!=null),sum=done.reduce((a,t)=>a+t.net,0);
  $('ownBoughtSum').textContent=l.length?`${l.length} paper ${l.length===1?'trade':'trades'}${done.length?`, ${inr(sum)} after charges`:''}`:'Nothing yet';
  box.replaceChildren(...(l.length?l.map(t=>el('div','ownBuy',el('span',null,hm(t.at)),el('b',null,t.name),el('span',null,t.open?'Still open':t.ended||'Closed'),el('b',t.net==null?'':t.net>0?'up':'down',t.net==null?t.open?'':'Not known':inr(t.net)))):[el('div','empty','No paper trade yet today. A trade shows here as soon as all checks have passed.')]))})}
 const cards={};
 function cardsNow(){for(const a of D.agents){let c=cards[a.name];if(!c){const box=$(LANE.includes(a.name)?'ownLane':SIDE.includes(a.name)?'ownSide':'ownRest');c=cards[a.name]={e:el('article','agent own'),age:el('span','age')};box.append(c.e)}
  c.age.textContent=ago(a.ageSeconds);
  keep(c.e,JSON.stringify([a.state,a.text,a.lines.map(l=>[l.symbol,l.text]),a.stopped]),()=>{c.e.className='agent own '+(a.state==='PROBLEM'?'rules':{find:'find',rules:'guard',desk:'desk',learn:'learn'}[HOME[a.name]]);
   const same=a.lines.length===1&&words(a.text).includes(words(a.lines[0].text)),L=a.state==='RESTING'||same?[]:a.lines,old=l=>l.at&&a.state==='WAITING'&&since(l.at)>120?hm(l.at)+' ':'';
   c.e.replaceChildren(...[el('h3',null,a.name,el('span','badge '+({WORKING:'good',PROBLEM:'bad'}[a.state]||''),STATE[a.state])),el('div','role',a.job),L.length&&a.state==='WORKING'&&LANE.concat('Level watcher').includes(a.name)?null:el('div','last',words(a.text)),L.length?el('ul','ownLines',...L.map(l=>el('li',({BLOCK:'no',WAIT:'wait'})[l.verdict]||'',old(l),l.symbol&&!String(l.text).startsWith(l.symbol)?el('b',null,l.symbol+' '):null,words(l.text)))):null,
    el('div','ownFoot',c.age,a.stopped?el('span',null,`stopped ${a.stopped} today`):null)].filter(Boolean))})}}
 function paint(){const t=D.today;$('ownSum').textContent=(t.bought?`Today: ${t.bought} bought on paper. `:'')+(t.looks?`Since ${t.since?hm(t.since):'the start'}: ${t.looks} looks, ${t.waits} waited for a level, ${Object.values(t.stops).reduce((a,b)=>a+b,0)} stopped`+(t.bought?'.':', none bought yet.'):'No look yet'+(t.bought?' since the app started.':' today.'));rows();looks();boughtNow();cardsNow();scene.apply();clock()}
 const clock=()=>document.querySelectorAll('.ownWhen').forEach(e=>{e.textContent=ago(since(e.dataset.at))});
 async function load(){if(document.hidden||$('ownPart').hidden)return;let d=null;try{const r=await fetch('/api/v1/autonomy/own-team',{cache:'no-store'});if(r.ok)d=await r.json()}catch(e){}
  failed=!d;$('ownErr').hidden=!failed;if(!d){if(D)scene.apply();return}D=d;skew=Date.now()-Date.parse(d.at);
  const L=(d.trips||[]).slice().reverse(),now=new Map(L.map(t=>[t.id,t.times]));if(shown)for(const t of L)if(shown.get(t.id)!==t.times)scene.add(t);shown=now;paint()}

 /* ---------- which team is shown ---------- */
 const tabs={own:$('tabOwn'),claude:$('tabClaude')},parts={own:$('ownPart'),claude:$('claudePart')};
 function show(k,save){for(const x in tabs){tabs[x].setAttribute('aria-pressed',String(x===k));parts[x].hidden=x!==k}if(save)try{localStorage.setItem('vx-team',k)}catch(e){}if(k==='own')load()}
 for(const k in tabs)tabs[k].onclick=()=>show(k,true);
 let first='own';try{if(localStorage.getItem('vx-team')==='claude')first='claude'}catch(e){}
 show(first);setInterval(load,4000);setInterval(()=>{if(!document.hidden)clock()},1000);document.addEventListener('visibilitychange',load);
 $('toGoods').onclick=e=>{try{if(parent!==window){e.preventDefault();parent.location.hash='#commodity/agents'}}catch(x){}};
})();
