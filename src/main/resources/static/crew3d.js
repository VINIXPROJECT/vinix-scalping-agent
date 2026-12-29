/* The agents in 3D. A small perspective renderer on a plain canvas (no library, works offline). VxScene(host, team) draws one team; the Claude crew is set up
   at the end of this file, your own agents in own.js.
   Everything drawn is real: a lit agent did something just now, a ribbon's width is how many candidates that agent stopped or passed,
   and a ball is one real candidate (or one look at an index) on its way. The "Example" button is the only invented thing, and it says so.
   View only: it never changes a setting or places an order. */
(()=>{
 const el=(t,c,x)=>{const e=document.createElement(t);if(c)e.className=c;if(x!=null)e.textContent=x;return e};
 const get=async u=>{try{const r=await fetch(u,{cache:'no-store'});return r.ok?await r.json():null}catch(e){return null}};
 const calm=matchMedia('(prefers-reduced-motion:reduce)').matches;
 const COL={find:'#5b9bff',ai:'#b492ff',rules:'#ffac5a',learn:'#f0d264',desk:'#3fcfe0',go:'#2fd897',no:'#ff6076'};
 const rgb=h=>[1,3,5].map(i=>parseInt(h.slice(i,i+2),16));
 const rgba=(h,a)=>{const c=rgb(h);return`rgba(${c[0]},${c[1]},${c[2]},${a})`};
 const mix=(h,k)=>{const c=rgb(h).map(v=>Math.round(k<0?v*(1+k):v+(255-v)*k));return`rgb(${c})`};

/* ---------- one team on its stage ---------- */
const VxScene=window.VxScene=(host,T)=>{
 const S={sel:null,story:null,cur:null,play:[],ribbons:[],dirty:true},N=T.nodes,GATE=T.gates;
 for(const k in N){N[k].name=k;N[k].age=null;N[k].last='';N[k].fact='';N[k].role='';N[k].flash=0}
 /* ---------- page parts ---------- */
 const stage=el('div','c3stage'),cv=el('canvas'),labels=el('div','c3labels'),status=el('div','c3status'),tools=el('div','c3tools');
 cv.setAttribute('aria-hidden','true');
 const bEx=el('button',null,'Show an example'),bView=el('button',null,'Reset view');bEx.type=bView.type='button';tools.append(bEx,bView);
 const example=el('div','c3example','Example, not a real trade');example.hidden=true;
 const legend=el('div','c3legend');
 for(const [c,t] of T.legend.map(([k,t])=>[COL[k],t])){const s=el('span',null,t),i=el('i');i.style.background=c;s.prepend(i);legend.append(s)}
 legend.append(el('span','c3hint','Bright: working now. Grey: waiting. Wider ribbon: more trades. Drag to turn.'));
 stage.append(cv,labels,status,tools,example);
 const info=el('div','c3info');info.setAttribute('role','status');
 host.append(stage,legend,info);
 const ctx=cv.getContext('2d');

 for(const k in N){const b=el('button','c3lab');b.type='button';b.append(el('b',null,k),el('small'));b.onclick=()=>{S.sel=S.sel===k?null:k;S.story=null;B.info();S.dirty=true};labels.append(b);N[k].lab=b}
 for(const k in GATE){const d=el('div','c3gate '+k);d.append(el('b',null,'0'),el('small',null,GATE[k].name));labels.append(d);GATE[k].lab=d}
 const bubble=el('div','c3bubble');bubble.hidden=true;labels.append(bubble);

 /* ---------- camera ---------- */
 const HOME={yaw:-.07,pitch:.64};let yaw=HOME.yaw,pitch=HOME.pitch,W=0,H=0,tall=false,scale=1,cx=0,cy=0;
 const at=p=>tall?{x:-p.z*.86-.05+(p.dx||0),y:p.y||0,z:-p.x*1.36+(p.dz||0)}:{x:p.x+(p.dx||0),y:p.y||0,z:p.z+(p.dz||0)};
 const DIST=27;
 function proj(p){const q=at(p),c=Math.cos(yaw),s=Math.sin(yaw),x=q.x*c-q.z*s,z=q.x*s+q.z*c,cp=Math.cos(pitch),sp=Math.sin(pitch),y2=q.y*cp+z*sp,d=DIST+z*cp-q.y*sp,k=DIST/d*scale;return{x:cx+x*k,y:cy-y2*k,k,d}}
 function resize(force){
  const w=stage.clientWidth;if(!w||(!force&&W&&Math.abs(w-W)<3))return;tall=w<(tall?740:710);const h=tall?760:Math.max(460,Math.min(640,w*.5));stage.style.height=h+'px';W=w;H=h;stage.classList.toggle('tall',tall);
  if(!moved){yaw=tall?0:HOME.yaw;pitch=tall?.98:HOME.pitch}
  const r=Math.min(2,devicePixelRatio||1);cv.width=w*r;cv.height=h*r;ctx.setTransform(r,0,0,r,0,0);
  scale=tall?w/10.2:w/16.6;cx=w*(tall?.5:.487);cy=h*(tall?.53:.505);S.dirty=true}
 let moved=false,drag=null;
 stage.addEventListener('pointerdown',e=>{if(e.target.closest('button'))return;drag=[e.clientX,e.clientY,yaw,pitch];if(e.pointerType==='mouse')stage.setPointerCapture(e.pointerId)});
 stage.addEventListener('pointermove',e=>{if(!drag)return;moved=true;yaw=Math.max(-.9,Math.min(.9,drag[2]+(e.clientX-drag[0])*.004));if(e.pointerType==='mouse')pitch=Math.max(.3,Math.min(1.25,drag[3]+(e.clientY-drag[1])*.003));S.dirty=true});
 for(const t of ['pointerup','pointercancel'])stage.addEventListener(t,()=>{drag=null});
 bView.onclick=()=>{moved=false;resize(true)};

 /* ---------- ribbons: a flat band in 3D between two points ---------- */
 const curve=(a,b,t)=>{const mx=a.x+(b.x-a.x)*.55;const u=1-t,x=u*u*u*a.x+3*u*u*t*mx+3*u*t*t*mx+t*t*t*b.x,z=u*u*u*a.z+3*u*u*t*a.z+3*u*t*t*b.z+t*t*t*b.z;return{x,z,y:(a.y0??.06)+Math.sin(t*Math.PI)*(a.lift||0)}};
 function band(a,b,w,color,alpha,flow,time){
  const n=26,L=[],R=[],mid=[];let prev=curve(a,b,0);
  for(let i=0;i<=n;i++){const p=curve(a,b,i/n),q=i<n?curve(a,b,(i+1)/n):p,dx=i<n?q.x-p.x:p.x-prev.x,dz=i<n?q.z-p.z:p.z-prev.z,l=Math.hypot(dx,dz)||1,ox=-dz/l*w/2,oz=dx/l*w/2;
   L.push(proj({x:p.x+ox,y:p.y,z:p.z+oz}));R.push(proj({x:p.x-ox,y:p.y,z:p.z-oz}));mid.push(p);prev=p}
  const s=proj(a),e=proj(b),g=ctx.createLinearGradient(s.x,s.y,e.x,e.y);g.addColorStop(0,rgba(color,alpha*.35));g.addColorStop(.5,rgba(color,alpha));g.addColorStop(1,rgba(color,alpha));
  ctx.beginPath();L.forEach((p,i)=>i?ctx.lineTo(p.x,p.y):ctx.moveTo(p.x,p.y));R.reverse().forEach(p=>ctx.lineTo(p.x,p.y));ctx.closePath();ctx.fillStyle=g;ctx.fill();
  if(flow){const m=Math.max(4,Math.round(Math.hypot(b.x-a.x,b.z-a.z)*1.6));for(let i=0;i<m;i++){const t=((i/m)+time*.00009*flow)%1,p=proj(curve(a,b,t));ctx.beginPath();ctx.arc(p.x,p.y,Math.max(1.2,.035*p.k),0,7);ctx.fillStyle=mix(color,.55);ctx.globalAlpha=.85*Math.sin(Math.PI*Math.min(1,Math.max(0,t)));ctx.fill();ctx.globalAlpha=1}}
 }

 /* ---------- solids ---------- */
 const ring=(p,r,y,n=28)=>{const o=[];for(let i=0;i<n;i++){const a=i/n*Math.PI*2;o.push(proj({x:p.x,z:p.z,y,dx:Math.cos(a)*r,dz:Math.sin(a)*r}))}return o};
 const poly=(pts,fill,stroke)=>{ctx.beginPath();pts.forEach((p,i)=>i?ctx.lineTo(p.x,p.y):ctx.moveTo(p.x,p.y));ctx.closePath();if(fill){ctx.fillStyle=fill;ctx.fill()}if(stroke){ctx.strokeStyle=stroke;ctx.stroke()}};
 const hull=pts=>{const p=pts.slice().sort((a,b)=>a.x-b.x||a.y-b.y),x=(o,a,b)=>(a.x-o.x)*(b.y-o.y)-(a.y-o.y)*(b.x-o.x),f=l=>{const h=[];for(const q of l){while(h.length>1&&x(h[h.length-2],h[h.length-1],q)<=0)h.pop();h.push(q)}h.pop();return h};return f(p).concat(f(p.reverse()))};
 const live=n=>n.age!=null&&n.age<=60;
 function drawAgent(n,time){
  const on=live(n)||n.flash>time,base=on?COL[n.kind]:'#5d6d8c',R=n.r*1.35,isSel=S.sel===n.name;
  if(on||isSel){const c=proj({x:n.x,y:0,z:n.z}),g=ctx.createRadialGradient(c.x,c.y,0,c.x,c.y,R*2.1*c.k);g.addColorStop(0,rgba(COL[n.kind],.42));g.addColorStop(1,rgba(COL[n.kind],0));ctx.save();ctx.translate(c.x,c.y);ctx.scale(1,Math.sin(pitch));ctx.translate(-c.x,-c.y);ctx.fillStyle=g;ctx.beginPath();ctx.arc(c.x,c.y,R*2.1*c.k,0,7);ctx.fill();ctx.restore()}
  const lo=ring(n,R,0),hi=ring(n,R,.2);poly(hull(lo.concat(hi)),mix(base,-.62));poly(hi,mix(base,-.42),isSel?'#fff':mix(base,-.05));
  const bob=on&&!calm?Math.sin(time*.0032+n.x)*.06:0,y=.2+n.r*(on?1.45:1.02)+bob;
  const sh=proj({x:n.x,y:.21,z:n.z});ctx.save();ctx.translate(sh.x,sh.y);ctx.scale(1,Math.sin(pitch));ctx.fillStyle='rgba(0,0,0,.35)';ctx.beginPath();ctx.arc(0,0,n.r*.85*sh.k,0,7);ctx.fill();ctx.restore();
  const p=proj({x:n.x,y,z:n.z}),r=n.r*p.k,g=ctx.createRadialGradient(p.x-r*.35,p.y-r*.45,r*.1,p.x,p.y,r);
  g.addColorStop(0,mix(base,.62));g.addColorStop(.45,base);g.addColorStop(1,mix(base,-.55));ctx.fillStyle=g;ctx.beginPath();ctx.arc(p.x,p.y,r,0,7);ctx.fill();
  /* face: a dark visor with two eyes, open when working, closed when waiting */
  const vw=r*1.25,vh=r*.56,vy=p.y-r*.02;ctx.fillStyle='rgba(6,14,32,.88)';ctx.beginPath();ctx.roundRect(p.x-vw/2,vy-vh/2,vw,vh,vh/2);ctx.fill();
  const blink=on&&!calm&&(time+n.x*900)%4200<130;ctx.fillStyle=on?mix(COL[n.kind],.7):'#8494b3';for(const s of [-1,1]){ctx.beginPath();if(on&&!blink)ctx.ellipse(p.x+s*r*.27,vy,r*.1,r*.15,0,0,7);else ctx.roundRect(p.x+s*r*.27-r*.12,vy-r*.025,r*.24,r*.06,r*.03);ctx.fill()}
  n.top=proj({x:n.x,y:.2+n.r*2.52,z:n.z});n.foot=proj({x:n.x,y:0,z:n.z,dz:-R});n.mid=p;
 }
 function drawGate(g,time){
  const w=tall?.95:.62,d=tall?.6:.95,h=g.h,c=[[-w,-d],[w,-d],[w,d],[-w,d]],lo=c.map(([dx,dz])=>proj({x:g.x,y:0,z:g.z,dx,dz})),hi=c.map(([dx,dz])=>proj({x:g.x,y:h,z:g.z,dx,dz})),lit=g.flash>time?.25:0;
  const faces=[[0,1,-.42],[1,2,-.6],[2,3,-.5],[3,0,-.55]].map(([a,b,s])=>({p:[lo[a],lo[b],hi[b],hi[a]],s,d:(lo[a].d+lo[b].d)/2})).sort((a,b)=>b.d-a.d);
  for(const f of faces)poly(f.p,mix(g.c,f.s+lit));poly(hi,mix(g.c,-.12+lit),mix(g.c,.4));
  g.top=proj({x:g.x,y:h,z:g.z,dz:d})}

 /* ---------- a ball that walks one candidate through the team ---------- */
 const start=j=>{S.play=[];S.cur=null;push(j)};
 function push(j){if(j.path.length)S.play.push(j);if(S.play.length>4)S.play.splice(0,S.play.length-4);S.dirty=true}
 const HOLD=1500,MOVE=650;
 function step(time){
  if(!S.cur){if(!S.play.length)return null;S.cur={...S.play.shift(),i:0,t0:time,said:-1};example.hidden=!S.cur.ex;S.sel=null}
  const c=S.cur,seg=time-c.t0,node=c.path[c.i];
  if(c.i<c.path.length){
   if(c.said!==c.i){c.said=c.i;node.n.flash=time+HOLD+200;const w={OK:'Passed',WARN:'Passed with a warning',BLOCK:'Stopped here',INFO:'Looked at it',WAIT:'Waits'}[node.v]||'Looked at it';S.story={h:c.title,p:node.name+': '+w+(node.text?'. '+node.text:'')};B.info();bubble.textContent=w;bubble.dataset.v=node.v;bubble.hidden=false}
   const a=node.n,b=c.i+1<c.path.length?c.path[c.i+1].n:GATE[c.gate];
   if(seg<HOLD)return{x:a.x,z:a.z,y:a.r*2.9+.3,on:a};
   bubble.hidden=true;const t=b?(seg-HOLD)/MOVE:1; /* no gate: it stays with the last agent */
   if(t>=1){c.i++;c.t0=time;if(c.i>=c.path.length){if(GATE[c.gate])GATE[c.gate].flash=time+900;S.story={h:c.title,p:c.outcome};B.info();c.t0=time}return step(time)}
   const e=t*t*(3-2*t),p=curve(a,b,e);return{x:p.x,z:p.z,y:.35+Math.sin(t*Math.PI)*.8}}
  if(seg>1600){S.cur=null;if(!S.play.length){example.hidden=true;setTimeout(()=>{if(!S.cur){S.story=null;B.info()}},3500)}}
  return null}

 /* ---------- draw ---------- */
 let lastT=0,visible=true;
 function floor(){ctx.lineWidth=1;const X=[-8.2,8.4],Z=[-5,5];for(let x=Math.ceil(X[0]);x<=X[1];x+=1){const a=proj({x,z:Z[0]}),b=proj({x,z:Z[1]});ctx.strokeStyle='rgba(120,160,230,.07)';ctx.beginPath();ctx.moveTo(a.x,a.y);ctx.lineTo(b.x,b.y);ctx.stroke()}for(let z=Z[0];z<=Z[1];z++){const a=proj({x:X[0],z}),b=proj({x:X[1],z});ctx.beginPath();ctx.moveTo(a.x,a.y);ctx.lineTo(b.x,b.y);ctx.stroke()}}
 function place(node,x,y,up){node.style.transform=`translate(-50%,${up?'-100%':'0'}) translate(${x.toFixed(1)}px,${y.toFixed(1)}px)`}
 function frame(time){
  requestAnimationFrame(frame);
  if(!visible||!W||time-lastT<30)return;
  const moving=!calm&&(S.ribbons.some(r=>r.f)||Object.values(N).some(n=>n&&n.name&&live(n)));
  if(!S.dirty&&!moving&&!S.cur&&!S.play.length&&!drag)return;lastT=time;S.dirty=false;
  ctx.clearRect(0,0,W,H);floor();
  for(const r of S.ribbons)band(r.a,r.b,r.w,r.c,r.al,calm?0:r.f,time);
  const ball=step(time);if(S.cur||ball)S.dirty=true;
  const items=[...Object.values(N).filter(n=>n&&n.name).map(n=>({d:proj(n).d,f:()=>drawAgent(n,time)})),...Object.values(GATE).map(g=>({d:proj(g).d,f:()=>drawGate(g,time)}))];
  items.sort((a,b)=>b.d-a.d).forEach(i=>i.f());
  if(ball){const p=proj(ball),r=.17*p.k,c=S.cur&&S.cur.path[S.cur.i]&&S.cur.path[S.cur.i].v==='BLOCK'?COL.no:'#fff',g=ctx.createRadialGradient(p.x,p.y,0,p.x,p.y,r*3);g.addColorStop(0,rgba(c==='#fff'?'#ffffff':c,.95));g.addColorStop(.3,rgba(c==='#fff'?'#ffffff':c,.8));g.addColorStop(1,rgba(c==='#fff'?'#ffffff':c,0));ctx.fillStyle=g;ctx.beginPath();ctx.arc(p.x,p.y,r*3,0,7);ctx.fill();if(ball.on)place(bubble,p.x,p.y-46)}
  for(const n of Object.values(N)){if(!n||!n.name)continue;n.lab.classList.toggle('sel',S.sel===n.name);if(tall)place(n.lab,n.foot.x,n.foot.y+1);else if(n.kind==='desk')place(n.lab,n.top.x,n.top.y-6,1);else place(n.lab,n.foot.x,n.foot.y+5)}
  for(const g of Object.values(GATE))place(g.lab,g.top.x,g.top.y-4,1)}

 Object.assign(S,{el,get,calm,COL,N,GATE,live,stage,status,info,example,bEx,start,push});
 const B=T.brain(S);
 new ResizeObserver(()=>resize()).observe(stage);new IntersectionObserver(e=>{visible=e[0].isIntersecting;S.dirty=true}).observe(stage);
 resize(true);B.info();requestAnimationFrame(frame);return B};

VxScene.COL=COL;
/* ---------- the Claude crew ---------- */
const host=document.getElementById('crew3d');if(!host)return;
 const LANE=['Scout','Strategist','Hunter','Analyst','Guardian','Executioner'];
 const DESK=['Bull researcher','Bear researcher','Market analyst','News analyst','Portfolio manager'];
 const KIND={Scout:'find',Strategist:'find',Hunter:'find',Analyst:'ai',Guardian:'rules',Executioner:'rules',Chronicler:'learn','AI scalper':'ai'};
 const N={};
 LANE.forEach((n,i)=>N[n]={x:-6.3+i*2.1,z:0.2,r:.42});
 DESK.forEach((n,i)=>N[n]={x:-4.2+i*2.1,z:3.6,r:.3,kind:'desk'});
 N['Chronicler']={x:-6.1,z:-3.9,r:.36};N['AI scalper']={x:-1.9,z:-4.1,r:.5};

const GATE={go:{x:6.7,z:.9,h:1.3,name:'Passed',c:COL.go,n:0},no:{x:6.7,z:-3.2,h:1.3,name:'Skipped',c:COL.no,n:0}};
 const PROC={'AI scalper':'Looks at every new 5-minute candle on NIFTY, BANKNIFTY and SENSEX and decides: call, put or skip'};
 for(const k in N)N[k].kind=N[k].kind||KIND[k];
window.crew3d=VxScene(host,{nodes:N,gates:GATE,legend:[['find','Finds trades'],['ai','AI decides'],['desk','Research desk'],['rules','Fixed rules'],['learn','Learns']],brain:S=>{
 const {status,example,stage,bEx,live,calm,start,push}=S,box=S.info;
 let crew=null,looks=[],auto=null,seenTr=null,seenLook=null;
 const today=t=>new Date(t).toLocaleDateString('en-CA',{timeZone:'Asia/Kolkata'})===new Date().toLocaleDateString('en-CA',{timeZone:'Asia/Kolkata'});
 const passed=t=>/^(Placed|Suggested)/.test(t.outcome||'');
 const stopper=t=>{if(passed(t))return null;if(/audit/i.test(t.outcome))return'Guardian';if(/lesson/i.test(t.outcome))return'Chronicler';
  const pm=(t.steps||[]).find(s=>s.agent==='Portfolio manager'&&s.verdict==='BLOCK');if(pm)return'Portfolio manager';const b=(t.steps||[]).find(s=>s.verdict==='BLOCK');return b&&N[b.agent]?b.agent:'Analyst'};
 const tookLook=l=>/^(CALL|PUT|RECLAIM_CALL|REJECTION_PUT)$/.test(l.decision),waitLook=l=>/^WAIT_/.test(l.decision)||l.decision==='EXPIRED';
 function count(){
  const tr=((crew&&crew.traces)||[]).filter(t=>today(t.at)),lk=looks.filter(l=>today(l.at)&&!waitLook(l)),stops={};let ok=0;for(const t of tr){const s=stopper(t);if(s)stops[s]=(stops[s]||0)+1;else ok++}
  const lt=lk.filter(tookLook).length,ls=lk.length-lt;GATE.go.n=ok+lt;GATE.no.n=tr.length-ok+ls;
  const w=n=>Math.min(1.05,.1+Math.sqrt(n)*.17),R=[];
  const lit=n=>live(N[n]);
  /* the lane every candidate walks */
  for(let i=0;i<LANE.length-1;i++){const a=N[LANE[i]],b=N[LANE[i+1]];R.push({a,b,w:.2,c:COL[a.kind],al:lit(LANE[i])?.5:.2,f:lit(LANE[i])?1:0})}
  R.push({a:N.Executioner,b:GATE.go,w:ok?w(ok):.1,c:COL.go,al:ok?.75:.18,f:ok?1:0});
  for(const d of DESK)R.push({a:N[d],b:N.Analyst,w:.09,c:COL.desk,al:lit(d)?.6:.17,f:lit(d)?1:0});
  for(const s of LANE)R.push({a:N[s],b:GATE.no,w:stops[s]?w(stops[s]):.06,c:COL.no,al:stops[s]?.62:.12,f:stops[s]?.8:0});
  if(stops['Portfolio manager'])R.push({a:N['Portfolio manager'],b:GATE.no,w:w(stops['Portfolio manager']),c:COL.no,al:.6,f:.8});
  R.push({a:N.Chronicler,b:stops.Chronicler?GATE.no:N.Scout,w:stops.Chronicler?w(stops.Chronicler):.08,c:stops.Chronicler?COL.no:COL.learn,al:.3,f:lit('Chronicler')?.6:0});
  R.push({a:N['AI scalper'],b:GATE.no,w:ls?w(ls):.06,c:COL.no,al:ls?.7:.12,f:ls?.8:0},{a:N['AI scalper'],b:GATE.go,w:lt?w(lt):.06,c:COL.go,al:lt?.75:.12,f:lt?1:0});
  S.ribbons=R;N._stops=stops;
  for(const k in GATE)GATE[k].lab.firstChild.textContent=GATE[k].n;
 }
 const clause=(s,k)=>{if(!s||/^No activity/.test(s))return'';let c=s.split(k==='AI scalper'?/: /:/; |\. /)[0].trim().replace(/\.$/,'');return c.length>60?c.slice(0,58).replace(/\s\S*$/,'')+'…':c};
 const ago=s=>s==null?'nothing yet today':s<90?s+' s ago':s<5400?Math.round(s/60)+' min ago':Math.round(s/3600)+' h ago';
 const hm=t=>new Date(t).toLocaleTimeString('en-IN',{hour:'2-digit',minute:'2-digit',hour12:false,timeZone:'Asia/Kolkata'});
 const lookWord=l=>tookLook(l)?(/PUT/.test(l.decision)?'Bought a put on ':'Bought a call on ')+l.symbol:(/^WAIT_/.test(l.decision)?'Waiting for a level on ':l.decision==='EXPIRED'?'Stopped waiting on ':l.decision==='SKIP'?'Skipped ':l.decision==='REJECTED'?'Blocked by a rule: ':'No AI answer for ')+l.symbol;
 function apply(){
  if(crew)for(const a of crew.agents||[]){const n=N[a.name];if(!n)continue;n.age=a.ageSeconds;n.last=a.last||'';n.fact=a.fact||'';n.role=a.role||''}
  const s=N['AI scalper'],l=looks.slice().sort((a,b)=>Date.parse(b.at)-Date.parse(a.at))[0];s.role=PROC['AI scalper'];
  if(l&&today(l.at)){s.lookAge=(Date.now()-Date.parse(l.at))/1000;s.last=lookWord(l)+' at '+hm(l.at)+(l.reason?': '+l.reason:'')}else{s.lookAge=null;s.last=''}
  /* it re-checks every 20 seconds while the agent runs in market hours, so it counts as awake for the length of one candle after a look */
  s.age=s.lookAge==null?null:Math.round(s.lookAge<=330&&auto&&auto.running?Math.min(s.lookAge,59):s.lookAge);
  for(const k in N){if(k==='_stops')continue;const n=N[k],on=live(n);n.lab.classList.toggle('on',on);n.lab.lastChild.textContent=clause(n.last,k)||'Waiting';n.lab.setAttribute('aria-label',k+': '+(n.last||'waiting'))}
  const u=(auto&&auto.universe)||{},awake=Object.keys(N).filter(k=>k!=='_stops'&&live(N[k])).length;
  status.textContent=!auto?'Connecting…':!auto.running?'The crew is resting. Start the agent to wake it up.':!u.regularSession?'The market is closed. The crew starts work at 09:15.':awake+' of 13 agents working now';
  status.dataset.on=String(!!(auto&&auto.running&&u.regularSession));
  count();info();S.dirty=true}
 function info(){
  box.replaceChildren();
  if(S.story){box.append(el('b',null,S.story.h),el('p',null,S.story.p));return}
  if(S.sel){const n=N[S.sel],st=(N._stops||{})[S.sel];box.append(el('b',null,S.sel),el('span','c3when',live(n)?'working now':S.sel==='AI scalper'&&n.lookAge!=null?'last look '+ago(Math.round(n.lookAge)):'last seen '+ago(n.age)),el('p','c3role',n.role),el('p',null,n.last||'Nothing yet today.'));if(n.fact)box.append(el('p','c3role',n.fact));if(st)box.append(el('p','c3role',`Stopped ${st} candidate${st>1?'s':''} today.`));return}
  const best=Object.values(N).filter(n=>n&&n.name&&n.last&&n.age!=null&&!/^No activity/.test(n.last)&&n.name!=='Executioner'&&n.name!=='Chronicler').sort((a,b)=>a.age-b.age)[0];
  if(best&&live(best)){const hs=N.Hunter,h=live(hs)?hs:best;box.append(el('b',null,h.name+' is working'),el('p',null,h.last))}
  else box.append(el('b',null,'Click an agent to see what it is doing'),el('p',null,'Every trade walks from Scout to Executioner. Each agent can stop it, and a stopped trade drops to Skipped.'))}

 /* ---------- a ball that walks one candidate through the crew ---------- */
 function journey(t,ex){
  const stop=stopper(t),path=[],by={};for(const s of t.steps||[])by[s.agent]=s;
  const add=(n,s)=>path.push({n:N[n],name:n,v:s?s.verdict:'INFO',text:s?s.text:''});
  if(stop&&!LANE.includes(stop)&&stop!=='Portfolio manager')add(stop,by[stop]);
  else for(const n of LANE){add(n,by[n]);if(n===stop)break;if(n==='Analyst'&&stop==='Portfolio manager'){add(stop,by[stop]);break}}
  return{path,gate:stop?'no':'go',title:t.underlying+(t.contract?' · '+t.contract:''),outcome:t.outcome,ex}}
 const lookTrip=l=>({path:[{n:N['AI scalper'],name:'AI scalper',v:tookLook(l)?'OK':'BLOCK',text:l.reason||''}],gate:tookLook(l)?'go':'no',title:lookWord(l),outcome:tookLook(l)?'Traded on paper':'Skipped'});
 async function poll(){if(document.hidden)return;const [a,s]=await Promise.all([get('/api/v1/autonomy'),get('/api/v1/strategy/skips')]);if(a)auto=a;
  if(s){looks=s.recent||[];const ids=looks.map(l=>l.at+l.symbol);if(seenLook){for(const l of looks.slice().sort((x,y)=>Date.parse(x.at)-Date.parse(y.at)))if(!seenLook.has(l.at+l.symbol)&&today(l.at)&&!waitLook(l))push(lookTrip(l))}seenLook=new Set(ids)}
  apply()}
 const api={info,
  update(d){crew=d;const tr=d.traces||[];
   /* some agents (Analyst, Guardian) only leave their work on the candidates they judged, so read it from there */
   for(const a of d.agents||[]){const t=tr.find(t=>(t.steps||[]).some(s=>s.agent===a.name));if(!t)continue;const age=Math.max(0,Math.round((Date.now()-Date.parse(t.at))/1000));
    if(a.ageSeconds==null||(age<a.ageSeconds&&LANE.indexOf(a.name)>2)){a.ageSeconds=age;a.last=t.underlying+': '+t.steps.find(s=>s.agent===a.name).text}}if(seenTr)for(const t of tr.slice().reverse())if(!seenTr.has(t.id))push(journey(t));seenTr=new Set(tr.map(t=>t.id));apply()},
  play(t){start(journey(t));stage.scrollIntoView({behavior:calm?'auto':'smooth',block:'nearest'})}};
 bEx.onclick=()=>{const S=(agent,verdict,text)=>({agent,verdict,text});
  start(journey({underlying:'Example',contract:'NIFTY call',outcome:'Skipped by the audit',steps:[S('Scout','OK','Live prices are fresh.'),S('Strategist','OK','Scalp rule on NIFTY.'),S('Hunter','OK','Price broke above the 20-minute high.'),S('Analyst','OK','Take it, confidence 64%.'),S('Guardian','BLOCK','The gap between buy and sell price is too wide.')]},true));
  push(journey({underlying:'Example',contract:'BANKNIFTY call',outcome:'Suggested. Waits for your approval.',steps:LANE.map(a=>S(a,'OK',{Scout:'Live prices are fresh.',Strategist:'Bounce rule on BANKNIFTY.',Hunter:'Price climbed back above VWAP.',Analyst:'Take it, confidence 71%.',Guardian:'All safety checks passed.',Executioner:'Order prepared with stop and target.'}[a]))},true))};
 poll();setInterval(poll,5000);return api}});
})();
