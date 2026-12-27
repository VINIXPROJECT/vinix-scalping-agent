/* Market: the whole market on one screen. The three indices, every stock's day so far, the strongest names, and one stock in detail. It only shows; it never trades. */
(()=>{'use strict';
 const el=(t,c,...k)=>{const e=document.createElement(t);if(c)e.className=c;for(const x of k)if(x!=null)e.append(x);return e};
 const svg=(t,a,...k)=>{const e=document.createElementNS('http://www.w3.org/2000/svg',t);for(const n in a)e.setAttribute(n,a[n]);for(const x of k)if(x!=null)e.append(x);return e};
 const get=async u=>{try{const r=await fetch(u,{cache:'no-store'});return r.ok?await r.json():null}catch(e){return null}};
 const num=(v,d=2)=>Number(v).toLocaleString('en-IN',{minimumFractionDigits:d,maximumFractionDigits:d});
 const pct=(v,d=2)=>v==null?'–':(v>0?'+':v<0?'−':'')+Math.abs(v).toFixed(d)+'%';
 const clock=m=>String(Math.floor(m/60)).padStart(2,'0')+':'+String(m%60).padStart(2,'0');
 const tone=v=>v>0?'up':v<0?'down':'flat';
 const OPEN=555,DAY=375;

 const root=el('div','mk');let theme='dark';try{theme=localStorage.getItem('vx-market-theme')||'dark'}catch(e){}root.dataset.theme=theme;

 /* ---------- controls ---------- */
 const find=el('input');find.type='search';find.placeholder='Find a stock';find.setAttribute('list','mkNames');find.setAttribute('aria-label','Find a stock');find.autocomplete='off';
 const names=el('datalist');names.id='mkNames';
 const seg=el('div','mkseg');seg.setAttribute('role','group');seg.setAttribute('aria-label','Which stocks');let side=0;const segB={};
 for(const [k,t] of [[0,'All'],[1,'Buyers lead'],[-1,'Sellers lead']]){const b=el('button',null,t+' ',el('b'));b.type='button';b.onclick=()=>{side=k;paint()};segB[k]=b;seg.append(b)}
 const status=el('span','mkstatus');status.setAttribute('role','status');
 const look=el('button','mklook');look.type='button';const setLook=()=>{look.textContent=theme==='dark'?'Light':'Dark';look.setAttribute('aria-label','Switch this page to '+look.textContent.toLowerCase())};setLook();
 look.onclick=()=>{theme=theme==='dark'?'light':'dark';root.dataset.theme=theme;try{localStorage.setItem('vx-market-theme',theme)}catch(e){}setLook();drawDay()};
 const pickName=()=>{const v=find.value.trim().toUpperCase();if(v&&(D.all||[]).some(x=>x.symbol===v)){choose(v);find.value='';find.blur();return true}return false};
 find.oninput=e=>{if(e.inputType==='insertReplacementText'||!e.inputType)pickName()};
 find.onkeydown=e=>{if(e.key!=='Enter'||pickName())return;const v=find.value.trim().toUpperCase(),m=v&&(D.all||[]).find(x=>x.symbol.startsWith(v));if(m){choose(m.symbol);find.value=''}};

 const empty=el('div','mkempty',el('h2',null,'Waiting for the market'),el('p',null,'This screen fills by itself a minute or two after live prices connect, from 09:15 to 15:30 on trading days. Zones appear after about half an hour, when there are enough candles.'));
 const indices=el('div','mkidx'),dayBox=el('section','mkcard mkday'),one=el('section','mkcard mkone'),lists=el('div','mklists'),tableBox=el('details','mkcard mktable'),ideas=el('section','mkcard');
 const mid=el('div','mkmid',dayBox,one);
 root.append(el('div','mkbar',find,names,seg,status,look),empty,indices,mid,lists,ideas,tableBox);

 /* ---------- a candle chart with zones ---------- */
 const charts=new Map();
 const sized=new ResizeObserver(es=>{for(const e of es){const c=charts.get(e.target);if(!e.target.isConnected&&c)continue;if(c&&Math.abs(c.w-e.contentRect.width)>1)requestAnimationFrame(()=>drawCandles(e.target,c.row,c.o))}});
 function chartHost(row,o){const h=el('div','mkchart');h.style.height=o.h+'px';charts.set(h,{row,o,w:0});sized.observe(h);return h}
 function dropCharts(box){box.querySelectorAll('.mkchart').forEach(h=>{sized.unobserve(h);charts.delete(h)})}
 function drawCandles(host,row,o){
  const W=host.clientWidth,H=o.h;charts.set(host,{row,o,w:W});if(W<60)return;
  const c=row.candles||[];if(c.length<2){host.replaceChildren(el('p','mknote',o.wait||'Candles are on their way'));return}
  const R=o.mini?6:Math.max(o.big?72:52,18+num(row.price).length*7),T=8,B=o.big?24:18,pw=W-R,n=Math.max(c.length,o.big?40:30),bw=pw/n;
  let lo=Infinity,hi=-Infinity;for(const k of c){lo=Math.min(lo,k[3]);hi=Math.max(hi,k[2])}lo=Math.min(lo,row.price);hi=Math.max(hi,row.price);
  const span=(hi-lo)||hi*.001,zones=(row.zones||[]).filter(z=>z.low>lo-span*.45&&z.high<hi+span*.45);for(const z of zones){lo=Math.min(lo,z.low);hi=Math.max(hi,z.high)}
  const pad=(hi-lo)*.06;lo-=pad;hi+=pad;const y=p=>T+(hi-p)/(hi-lo)*(H-T-B),x=i=>(i+.5)*bw,fix=v=>v.toFixed(1);
  const s=svg('svg',{width:W,height:H,role:'img','aria-label':`${row.symbol} today, 3-minute candles, now ${num(row.price)}`});
  const first=c[0][0];const hour=[60,120,180].find(h=>h/3*bw>=46)||240;for(let m=Math.ceil(first/hour)*hour;m<first+n*3;m+=hour){const gx=(m-first)/3*bw;if(gx<16||gx>pw-12)continue;s.append(svg('line',{x1:gx,x2:gx,y1:T,y2:H-B,class:'grid'}),svg('text',{x:gx,y:H-5,class:'tick','text-anchor':'middle'},clock(m)))}
  for(const z of zones){const zx=Math.max(0,(z.from-first)/3*bw),zy=y(z.high),zh=Math.max(3,y(z.low)-zy),k=z.buy?'up':'down';s.append(svg('rect',{x:zx,y:zy,width:pw-zx,height:zh,class:'zone '+k}));
   if(o.big||!o.mini&&pw>240)s.append(svg('text',{x:pw-6,y:z.buy?zy+zh+12:zy-5,class:'zlabel','text-anchor':'end'},z.buy?'Buy zone':'Sell zone'))}
  if(o.big&&c.some(k=>k[5]>0)){ /* volume at each price, behind the candles */
   const N=32,v=new Array(N).fill(0),l0=Math.min(...c.map(k=>k[3])),h0=Math.max(...c.map(k=>k[2])),w=(h0-l0)/N||1;
   for(const k of c){const a=Math.min(N-1,Math.floor((k[3]-l0)/w)),b=Math.min(N-1,Math.floor((k[2]-l0)/w));for(let i=a;i<=b;i++)v[i]+=k[5]/(b-a+1)}
   const mx=Math.max(...v),top=v.indexOf(mx);v.forEach((q,i)=>{if(q>0){const yy=y(l0+(i+1)*w),hh=Math.max(1,y(l0+i*w)-yy-2);s.append(svg('rect',{x:0,y:yy+1,width:q/mx*pw*.26,height:hh,class:i===top?'vol top':'vol'}))}});
   s.append(svg('text',{x:mx?pw*.26+6:6,y:y(l0+(top+.5)*w)+4,class:'zlabel'},'Busiest price'))}
  if(row.average&&row.average>lo&&row.average<hi)s.append(svg('line',{x1:0,x2:pw,y1:y(row.average),y2:y(row.average),class:'avg'}));
  const wick={up:'',down:''},body={up:'',down:''},half=Math.max(.5,Math.min(5,bw*.34));
  c.forEach((k,i)=>{const t=k[4]>=k[1]?'up':'down',cx=x(i),a=y(Math.max(k[1],k[4])),b=Math.max(a+1,y(Math.min(k[1],k[4])));wick[t]+=`M${fix(cx)} ${fix(y(k[2]))}V${fix(y(k[3]))}`;body[t]+=`M${fix(cx-half)} ${fix(a)}H${fix(cx+half)}V${fix(b)}H${fix(cx-half)}Z`});
  for(const t of ['up','down'])s.append(svg('path',{d:wick[t],class:'wick '+t}),svg('path',{d:body[t],class:'body '+t}));
  const py=y(row.price);s.append(svg('line',{x1:x(c.length-1),x2:pw,y1:py,y2:py,class:'last'}));
  /* price labels on the right, pushed apart */
  const tags=o.mini?[]:[{v:row.price,k:'now'}];if(o.big){for(const z of zones.slice(0,3))tags.push({v:z.buy?z.high:z.low,k:z.buy?'up':'down'});if(row.average&&row.average>lo&&row.average<hi)tags.push({v:row.average,k:'avgt'})}
  tags.sort((a,b)=>b.v-a.v);tags.forEach(t=>t.y=y(t.v));const at=tags.findIndex(t=>t.k==='now'),gap=21;for(let i=at-1;i>=0;i--)tags[i].y=Math.min(tags[i].y,tags[i+1].y-gap);for(let i=at+1;i<tags.length;i++)tags[i].y=Math.max(tags[i].y,tags[i-1].y+gap);
  for(const t of tags){s.append(svg('rect',{x:pw+4,y:t.y-9,width:R-6,height:18,rx:4,class:'chip '+t.k}),svg('text',{x:W-7,y:t.y+4.5,class:'chipt '+t.k,'text-anchor':'end'},num(t.v)))}
  const cross=svg('line',{x1:0,x2:0,y1:T,y2:H-B,class:'cross',visibility:'hidden'}),tip=el('div','mktip');tip.hidden=true;s.append(cross);
  host.onpointermove=e=>{const r=host.getBoundingClientRect(),i=Math.max(0,Math.min(c.length-1,Math.floor((e.clientX-r.left)/bw))),k=c[i];cross.setAttribute('x1',x(i));cross.setAttribute('x2',x(i));cross.setAttribute('visibility','visible');tip.hidden=false;tip.replaceChildren(el('b',null,num(k[4])),` at ${clock(k[0]+3)}`,el('br'),`high ${num(k[2])}, low ${num(k[3])}`);tip.style.left=(x(i)>pw/2?4:pw-tip.offsetWidth-4)+'px'};
  host.onpointerleave=()=>{cross.setAttribute('visibility','hidden');tip.hidden=true};
  host.replaceChildren(s,tip)}

 /* ---------- pieces ---------- */
 const who=r=>!r.n?'Not known yet':r.side>0?'Buyers in control':r.side<0?'Sellers in control':'Nobody in control';
 function signs(r){const p=el('span','mkpips');for(const s of (r.signs||[]))p.append(el('i',s.dir>0?'up':s.dir<0?'down':''));p.setAttribute('aria-hidden','true');return p}
 const signText=r=>r.n?`${r.agree} of ${r.n} signs`:'';
 const verdict=r=>el('div','mkwho '+tone(r.side),el('strong',null,who(r)),signs(r),el('span',null,signText(r)));
 const move=v=>el('span','mkmove '+tone(v),v>0?'▲ ':v<0?'▼ ':'',pct(v));
 const fact=(k,v,t)=>el('div',null,el('dt',null,k),el('dd',t||null,v));
 const near=(z,b)=>!z?'None close':z.awayPct<.005?'Price is in it':`${num(z.low)} to ${num(z.high)}`;
 const heavy=v=>v==null?'Not known yet':v>.2?'Mostly buyers':v<-.2?'Mostly sellers':'Mixed';
 const oi=r=>r.positions?`${r.positions} (${pct(r.oiChangePct,1)})`:'Not known yet';

 let D={},P={},sel='',S=null,sigs={},timer=0,ticks=0,on=false;
 const same=(k,v)=>{const s=JSON.stringify(v);if(sigs[k]===s)return true;sigs[k]=s;return false};

 function paint(){
  const seen=!!D.at,all=D.all||[];empty.hidden=seen;for(const b of [indices,lists,tableBox])b.hidden=!seen;mid.hidden=!seen&&!hasPaths();one.hidden=!seen;
  status.className='mkstatus '+(D.live?'live':'');status.textContent=!seen?'No live prices yet':(D.live?'Live ':'Last seen ')+new Date(D.at).toLocaleTimeString('en-IN',{hour:'2-digit',minute:'2-digit',second:'2-digit',hour12:false,timeZone:'Asia/Kolkata'});
  for(const k in segB){segB[k].setAttribute('aria-pressed',String(+k===side));segB[k].querySelector('b').textContent=k==='0'?all.length:all.filter(x=>x.side===+k).length}
  if(!same('names',all.map(x=>x.symbol)))names.replaceChildren(...all.map(x=>{const o=el('option');o.value=x.symbol;return o}));
  if(!same('idx',D.indices)){dropCharts(indices);indices.replaceChildren(...(D.indices||[]).map(r=>{
   const h=chartHost(r,{h:170});return el('section','mkcard mkindex',el('header',null,el('h2',null,r.symbol),el('div','mkpx',num(r.price)),move(r.changePct)),verdict(r),h,
    el('dl','mkfacts',fact('Hurried buyers',r.buyPct==null?'Not known yet':r.buyPct.toFixed(0)+'%'),fact('Heavy shares',heavy(r.heavyUp)),fact('Futures positions',oi(r)),fact('Buy zone',near(r.buyZone)),fact('Sell zone',near(r.sellZone))))}))}
  if(!sel&&seen){const f=(D.buyers||[])[0]||(D.sellers||[])[0];if(f){sel=f.symbol;loadOne()}}
  if(!same('lists',[D.buyers,D.sellers,side,sel])){dropCharts(lists);lists.replaceChildren(...[[1,'Buyers lead',D.buyers],[-1,'Sellers lead',D.sellers]].filter(x=>!side||x[0]===side).map(([k,t,l])=>
   el('section','mklist',el('h2',null,t),(l||[]).length?el('div','mkgrid',...l.map(mini)):el('p','mknote',k>0?'No stock has buyers clearly in control right now.':'No stock has sellers clearly in control right now.'))))}
  paintIdeas();paintTable();drawDay()}

 function mini(r){const b=el('button','mkcard mkmini '+tone(r.side),el('span','mkname',r.symbol),move(r.changePct),el('span','mksub',signs(r),`${r.agree} of ${r.n}, strength ${r.strength}`),el('span','mkprice',num(r.price)),chartHost(r,{h:92,mini:true}));
  b.type='button';b.setAttribute('aria-pressed',String(r.symbol===sel));b.onclick=()=>choose(r.symbol,true);return b}

 /* ---------- one stock ---------- */
 function choose(s,jump){sel=s;S=null;sigs.one='';paintOne();loadOne();paint();if(jump&&matchMedia('(max-width:1100px)').matches)one.scrollIntoView({behavior:matchMedia('(prefers-reduced-motion:reduce)').matches?'auto':'smooth',block:'start'})}
 async function loadOne(){const s=sel;if(!s)return;const r=await get('/api/v1/flow/stock?symbol='+encodeURIComponent(s));if(s!==sel)return;if(r&&!r.unknown){const again=!(r.candles||[]).length&&!(S&&S.tries>6);r.tries=(S&&S.tries||0)+1;S=r;paintOne();if(again&&on)setTimeout(loadOne,2000)}}
 function paintOne(){const r=S;if(!r){one.replaceChildren(el('h2',null,sel||'Pick a stock'),el('p','mknote',sel?'Loading':'Pick a stock from the lists below or the search box.'));return}
  if(same('one',[r.price,r.candles,r.zones,r.signs,r.strength,r.positions,r.oiChangePct]))return;dropCharts(one);
  const z=(r.zones||[]).find(q=>q.buy===(r.side>=0));
  one.replaceChildren(el('header',null,el('h2',null,r.symbol),el('div','mkpx',num(r.price)),move(r.changePct)),verdict(r),chartHost(r,{h:300,big:true}),
   el('dl','mkfacts',...(r.signs||[]).map(s=>fact(s.name[0].toUpperCase()+s.name.slice(1),s.dir>0?'▲ Buyers':s.dir<0?'▼ Sellers':'Undecided',tone(s.dir))),fact('Strength today',`${r.strength} of 100`),fact('Futures positions',oi(r)),
    z?fact(z.buy?'Buy zone':'Sell zone',`${num(z.low)} to ${num(z.high)}, quality ${z.quality}${z.notes&&z.notes.length?' ('+z.notes.join(', ')+')':''}`):null))}

 /* ---------- every stock's day ---------- */
 const cv=el('canvas'),over=el('div','mktip'),hint=el('p','mknote');cv.setAttribute('role','img');over.hidden=true;const plot=el('div','mkplot',cv,over);
 dayBox.append(el('header',null,el('h2',null,'The day so far'),el('span','mkcount')),plot,hint);
 new ResizeObserver(()=>requestAnimationFrame(drawDay)).observe(plot);
 let lines=[],hot='',geo=null;
 const hasPaths=()=>P.paths&&Object.keys(P.paths).length>0;
 function drawDay(){
  const W=plot.clientWidth,H=plot.clientHeight;if(W<80||dayBox.offsetParent===null)return;const dpr=devicePixelRatio||1;cv.width=W*dpr;cv.height=H*dpr;cv.style.width=W+'px';cv.style.height=H+'px';
  const g=cv.getContext('2d');g.scale(dpr,dpr);const css=getComputedStyle(root),C=n=>css.getPropertyValue(n).trim();
  const info=new Map((D.all||[]).map(x=>[x.symbol,x]));lines=[];const today=hasPaths();
  if(today)for(const k in P.paths){const i=info.get(k);if(side&&(!i||i.side!==side))continue;const p=P.paths[k].slice();if(i&&D.live&&p.length)p[p.length-1]=i.changePct;let l=p.length-1;while(l>=0&&p[l]==null)l--;if(l>=0)lines.push({k,p,end:p[l],l})}
  dayBox.querySelector('.mkcount').textContent=D.at?`${D.up} up, ${D.down} down`:P.day?P.day:'';
  g.font='12px "IBM Plex Sans",system-ui,sans-serif';if(!lines.length){hint.textContent=side&&today?'No stock on this side right now.':'One line per stock appears here as the day goes on.';geo=null;return}
  hint.textContent='One line per stock, up or down since yesterday’s close. Point at a line for its name, click to open it.';
  const vals=lines.flatMap(l=>l.p.filter(v=>v!=null)).sort((a,b)=>a-b),q=f=>vals[Math.min(vals.length-1,Math.floor(vals.length*f))];
  const far=(v,b)=>Math.abs(v)>3*Math.abs(b)?b*2.5:v; // one wild stock must not flatten all the others
  const hi=Math.max(1,far(vals[vals.length-1],q(.98)))*1.05,lo=Math.min(-1,far(vals[0],q(.02)))*1.05,L=34,R=W<520?122:136,T=8,B=22,slots=Math.max(20,...lines.map(l=>l.p.length));
  const X=i=>L+i/(slots-1)*(W-L-R),Y=v=>T+(hi-v)/(hi-lo)*(H-T-B);geo={X,Y,L,R,W,slots};
  g.lineWidth=1;const step=(hi-lo)>14?4:(hi-lo)>7?2:1;for(let v=Math.ceil(lo/step)*step;v<=hi;v+=step){g.strokeStyle=C(v===0?'--axis':'--grid');g.beginPath();g.moveTo(L,Y(v));g.lineTo(W-R,Y(v));g.stroke();g.fillStyle=C('--dim');g.textAlign='right';g.fillText((v>0?'+':'')+v+'%',L-5,Y(v)+4)}
  g.textAlign='center';const hour=[60,120].find(h=>h/3/slots*(W-L-R)>=46)||180;for(let m=600;m<OPEN+slots*3;m+=hour){const x=X((m-OPEN)/3);if(x<W-R-10)g.fillText(clock(m),x,H-5)}
  g.save();g.beginPath();g.rect(L,T-4,W-L-R+4,H-T-B+8);g.clip();
  const one=(l,w,a)=>{g.strokeStyle=C(l.end>0?'--up':l.end<0?'--down':'--dim');g.lineWidth=w;g.globalAlpha=a;g.beginPath();let pen=false;l.p.forEach((v,i)=>{if(v==null){pen=false;return}pen?g.lineTo(X(i),Y(v)):g.moveTo(X(i),Y(v));pen=true});g.stroke();g.globalAlpha=1};
  lines.sort((a,b)=>Math.abs(a.end)-Math.abs(b.end));const base=lines.length>80?.26:.45;for(const l of lines)one(l,1,base);
  const ends=[...lines].sort((a,b)=>b.end-a.end),many=W<520?4:6,up=ends.filter(l=>l.end>0).slice(0,many),dn=ends.filter(l=>l.end<0).slice(-many).reverse();
  for(const l of [...up.slice(0,3),...dn.slice(0,3)])one(l,1.8,.95);const h=lines.find(l=>l.k===(hot||sel));if(h){g.shadowColor=C('--card');g.shadowBlur=4;one(h,3,1);g.shadowBlur=0}
  g.restore();
  g.textAlign='left';const lab=(l,yy)=>{g.fillStyle=C(l.end>0?'--up':'--down');g.fillRect(W-R+6,yy-5,3,11);g.fillStyle=C('--text');g.font=(l.k===(hot||sel)?'600 ':'')+'12px "IBM Plex Sans",system-ui,sans-serif';let t=l.k;const w=R-58;while(g.measureText(t).width>w&&t.length>3)t=t.slice(0,-2)+'…';g.fillText(t,W-R+13,yy+5);g.textAlign='right';g.fillStyle=C('--dim');g.fillText(pct(l.end,1),W-2,yy+5);g.textAlign='left'};
  let yy=-99;for(const l of up){yy=Math.max(T+6,yy+17,Y(l.end));lab(l,yy)}let stop=yy;yy=H+99;for(const l of dn){yy=Math.min(H-B-2,yy-17,Y(l.end));if(yy>stop+15)lab(l,yy)}
  cv.setAttribute('aria-label',`${lines.length} stocks today. Highest ${ends[0].k} ${pct(ends[0].end)}, lowest ${ends[ends.length-1].k} ${pct(ends[ends.length-1].end)}. The full list is in the table below.`)}
 cv.onpointermove=e=>{if(!geo)return;const r=cv.getBoundingClientRect(),mx=e.clientX-r.left,my=e.clientY-r.top;const i=Math.max(0,Math.min(geo.slots-1,Math.round((mx-geo.L)/(geo.W-geo.L-geo.R)*(geo.slots-1))));let b=null,bd=26;for(const l of lines){const j=Math.min(i,l.l),v=l.p[j];if(v==null)continue;const d=Math.abs(geo.Y(v)-my);if(d<bd){bd=d;b=l}}
  const k=b?b.k:'';cv.style.cursor=b?'pointer':'';if(k!==hot){hot=k;requestAnimationFrame(drawDay)}over.hidden=!b;if(b){const j=Math.min(i,b.l);over.replaceChildren(el('b',null,b.k),` ${pct(b.p[j])} at ${clock(OPEN+j*3)}`,el('br'),`now ${pct(b.end)}`);over.style.left=Math.max(0,Math.min(geo.W-over.offsetWidth,mx+14))+'px';over.style.top=Math.max(0,my-54)+'px'}};
 cv.onpointerleave=()=>{over.hidden=true;if(hot){hot='';drawDay()}};cv.onclick=()=>{if(hot)choose(hot)};

 /* ---------- ideas on trial and the full list ---------- */
 const table=(heads,rows)=>{const t=el('table'),h=el('tr'),b=el('tbody');heads.forEach(x=>{const c=el('th',null,x);c.scope='col';h.append(c)});rows.forEach(r=>{const tr=el('tr');r.forEach(c=>tr.append(el('td',null,c)));b.append(tr)});t.append(el('thead',null,h),b);return el('div','mkscroll',t)};
 function paintIdeas(){const r=D.record;ideas.hidden=!r||!D.at&&!(r.recent||[]).length;if(ideas.hidden||same('ideas',r))return;const n=r.finished||0,need=r.needed||50,out={STOP:'Stop',TARGET:'Target',TIME:'End of day',UNKNOWN:'No result'};
  ideas.replaceChildren(el('h2',null,'Stock ideas on trial'),el('p','mknote',`Strong order flow next to a good zone on the same side. Each idea is checked on the stock's own price, with costs taken off. No order and no paper trade is made. ${n<need?`${n} of ${need} finished, too early to judge.`:`${n} finished: ${r.won} won, ${pct(r.averagePct)} on average after costs.`}`),
   (r.recent||[]).length?table(['Stock','Idea','Price then','Stop','Target','Result'],r.recent.map(x=>[x.symbol,x.buy?'Up':'Down',num(x.entry),num(x.stop),num(x.target),x.outcome?out[x.outcome]+(x.netPct==null?'':', '+pct(x.netPct)):'Running'])):el('p','mknote','No idea yet.'))}
 let order='strength';const sum=el('summary',null,'All stocks'),tbl=el('div');tableBox.append(sum,tbl);tableBox.ontoggle=()=>{sigs.table='';paintTable()};
 function paintTable(){if(!tableBox.open)return;const l=(D.all||[]).filter(x=>!side||x.side===side);if(same('table',[l,order]))return;const by={strength:(a,b)=>b.strength-a.strength,move:(a,b)=>Math.abs(b.changePct)-Math.abs(a.changePct),name:(a,b)=>a.symbol<b.symbol?-1:1}[order];
  const pick=el('select');for(const [v,t] of [['strength','Strongest order flow first'],['move','Biggest move first'],['name','By name']]){const o=el('option',null,t);o.value=v;o.selected=v===order;pick.append(o)}pick.setAttribute('aria-label','Order of the list');pick.onchange=()=>{order=pick.value;paintTable()};
  const keep=tbl.querySelector('.mkscroll'),top=keep?keep.scrollTop:0;tbl.replaceChildren(pick,table(['Stock','Price','Today','In control','Signs','Strength'],[...l].sort(by).map(x=>{const b=el('button','mklink',x.symbol);b.type='button';b.onclick=()=>{choose(x.symbol);one.scrollIntoView({block:'nearest'})};return[b,num(x.price),move(x.changePct),x.side>0?'Buyers':x.side<0?'Sellers':'Nobody',signText(x)||'–',x.strength]})));tbl.querySelector('.mkscroll').scrollTop=top}

 async function tick(){if(!on||document.hidden)return;const i=ticks++;const [d,p]=await Promise.all([get('/api/v1/flow'),i%12===0?get('/api/v1/flow/paths'):null]);if(p)P=p;if(d)D=d;paint();if(i%3===2)loadOne()}
 window.VxMarket={node:root,start(){if(on)return;on=true;ticks=0;tick();timer=setInterval(tick,5000);requestAnimationFrame(drawDay)},stop(){on=false;clearInterval(timer)}};
})();
