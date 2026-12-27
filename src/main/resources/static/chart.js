(function(){
const $=id=>document.getElementById(id);
const esc=s=>String(s==null?'':s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
const fmt=v=>v==null?'-':Number(v).toLocaleString('en-IN',{minimumFractionDigits:2,maximumFractionDigits:2});
const hhmm=t=>new Date(t*1000).toLocaleTimeString('en-IN',{hour:'2-digit',minute:'2-digit',hour12:false,timeZone:'Asia/Kolkata'});
let cur=null,hover=-1,geo=null;
const cv=$('cv'),tip=$('tip');
function saved(){try{return localStorage.getItem('vinixChartSym')}catch(e){return null}}
function save(v){try{localStorage.setItem('vinixChartSym',v)}catch(e){}}
async function j(u){const r=await fetch(u,{credentials:'same-origin'});if(!r.ok){let m=r.status;try{m=(await r.json()).message||m}catch(e){}throw new Error(m)}return r.json()}
async function loadList(){
 try{const d=await j('/api/v1/chart/underlyings');const s=$('sym'),keep=s.value||saved();
  s.innerHTML=(d.items||[]).map(x=>`<option>${esc(x)}</option>`).join('');
  if(keep&&(d.items||[]).includes(keep))s.value=keep;
  if(!(d.items||[]).length)show(d.note||'Nothing is being watched yet.');
 }catch(e){show('Could not load the list: '+e.message)}
}
function show(t){$('msg').hidden=!t;$('msg').textContent=t||'';cv.style.display=t?'none':'block'}
async function refresh(){
 const sym=$('sym').value;if(!sym)return;save(sym);
 try{const d=await j('/api/v1/chart?symbol='+encodeURIComponent(sym));
  if(!d.chart){show('No completed candles yet for '+sym+'. The first 5-minute candle closes at 09:20.');return}
  show('');cur=d;draw();side(d);
  $('status').textContent='Updated '+new Date().toLocaleTimeString('en-IN',{hour12:false,timeZone:'Asia/Kolkata'})+' IST. '+(d.chart.sessionOpen?'Market open.':'Market closed: showing '+d.chart.day+'.')+' Candles are drawn only when complete, as the AI sees them; the dark dotted line is the live price.';
 }catch(e){show(e.message)}
}
function side(d){
 const a=d.chart.ai,c=d.chart;
 const up=a.price!=null&&a.vwap!=null?(a.price>=a.vwap?'above':'below'):null;
 const tr=a.ema9!=null&&a.ema20!=null?(a.ema9>a.ema20?'EMA 9 above EMA 20: short-term up':'EMA 9 below EMA 20: short-term down'):null;
 $('aiview').innerHTML=
  `<span>Price</span><b>${fmt(a.price)}</b>`+
  `<span>Session VWAP</span><b>${fmt(a.vwap)}</b>${up?`<span class="sub">Price is ${up} VWAP</span>`:''}`+
  `<span>EMA 9</span><b>${fmt(a.ema9)}</b><span>EMA 20</span><b>${fmt(a.ema20)}</b>${tr?`<span class="sub">${tr}</span>`:''}`+
  `<span>Average 5-minute range (ATR)</span><b>${fmt(a.atr5)}</b>`+
  `<span>Gap at the open</span><b>${a.gapPct==null?'-':a.gapPct+'%'}</b>`+
  `<span>Previous day high / low</span><b>${fmt(c.prevHigh)} / ${fmt(c.prevLow)}</b>`+
  `<span>Previous close</span><b>${fmt(c.prevClose)}</b>`+
  `<span>Today high / low</span><b>${fmt(c.dayHigh)} / ${fmt(c.dayLow)}</b>`;
 const ts=d.trades||[];
 $('trs').innerHTML=ts.length?ts.slice().reverse().map(t=>{const o=t.status==='OPEN';return `<div class="dec"><span class="k">${esc(t.rule)}</span> ${esc(t.option)} <span class="muted">${hhmm(t.openedAt)}${o?'':' to '+hhmm(t.closedAt||t.openedAt)}</span><div class="muted">Index ${fmt(t.entry)}, stop ${fmt(t.stop)}, target ${fmt(t.target)}. ${o?'<b>Open now</b>, out by '+(t.timeStopAt?hhmm(t.timeStopAt):'-'):esc(t.outcome)+(t.r==null?'':', '+(t.r>0?'+':'')+t.r.toFixed(2)+'R')+(t.rupees==null?'':', INR '+t.rupees)}</div></div>`}).join(''):'No paper trade on '+esc(d.symbol)+' today.';
 const ds=d.decisions||[];
 $('decs').innerHTML=ds.length?ds.map(x=>`<div class="dec"><span class="k">${esc(x.kind)}</span> ${esc(x.outcome)} <span class="muted">${hhmm(Date.parse(x.at)/1000)}</span><div class="muted">${esc(x.reason)}</div></div>`).join(''):'None yet for '+esc(d.symbol)+'. AI mode: '+esc(d.aiMode)+'.';
}
function draw(){
 if(!cur||!cur.chart)return;const c=cur.chart,bars=c.bars;
 const dpr=window.devicePixelRatio||1,W=cv.clientWidth,H=cv.clientHeight;cv.width=W*dpr;cv.height=H*dpr;
 const g=cv.getContext('2d');g.setTransform(dpr,0,0,dpr,0,0);g.clearRect(0,0,W,H);
 const L=8,R=70,T=12,B=28,pw=W-L-R,ph=H-T-B;
 let lo=Math.min(...bars.map(b=>b.l)),hi=Math.max(...bars.map(b=>b.h));
 for(const b of bars)for(const v of [b.vwap,b.ema9,b.ema20])if(v!=null){lo=Math.min(lo,v);hi=Math.max(hi,v)}
 if(c.live!=null){lo=Math.min(lo,c.live);hi=Math.max(hi,c.live)}
 const span=hi-lo||1;const near=v=>v!=null&&v>=lo-span*.25&&v<=hi+span*.25;
 for(const v of [c.prevHigh,c.prevLow])if(near(v)){lo=Math.min(lo,v);hi=Math.max(hi,v)}
 const trs=(cur.trades||[]);
 for(const t of trs){const vs=t.status==='OPEN'?[t.entry,t.stop,t.target]:[t.entry,t.exit];for(const v of vs)if(v!=null&&near(v)){lo=Math.min(lo,v);hi=Math.max(hi,v)}}
 const pad=(hi-lo)*.06;lo-=pad;hi+=pad;
 const y=v=>T+ph*(1-(v-lo)/(hi-lo));
 const slots=Math.max(bars.length+2,40),step=pw/slots,bw=Math.max(2,step*.62),x=i=>L+step*(i+1);
 g.font='12px system-ui,sans-serif';g.textBaseline='middle';
 const grid='#e2e8f1',dim='#5a6a80';
 for(let k=0;k<=5;k++){const v=lo+(hi-lo)*k/5,yy=y(v);g.strokeStyle=grid;g.lineWidth=1;g.beginPath();g.moveTo(L,yy);g.lineTo(L+pw,yy);g.stroke();g.fillStyle=dim;g.textAlign='left';g.fillText(fmt(v),L+pw+6,yy)}
 g.textAlign='center';g.textBaseline='top';for(let i=0;i<bars.length;i+=6){g.fillStyle=dim;g.fillText(hhmm(bars[i].t),x(i),T+ph+8)}
 const hline=(v,color,dash,label)=>{if(!near(v))return;g.setLineDash(dash);g.strokeStyle=color;g.lineWidth=1;g.beginPath();g.moveTo(L,y(v));g.lineTo(L+pw,y(v));g.stroke();g.setLineDash([]);g.fillStyle=color;g.textAlign='left';g.textBaseline='bottom';g.fillText(label,L+4,y(v)-2)};
 hline(c.prevHigh,'#8a97ab',[6,4],'prev high');hline(c.prevLow,'#8a97ab',[6,4],'prev low');
 const line=(key,color,w)=>{g.strokeStyle=color;g.lineWidth=w;g.beginPath();let s=false;bars.forEach((b,i)=>{const v=b[key];if(v==null)return;s?g.lineTo(x(i),y(v)):g.moveTo(x(i),y(v));s=true});g.stroke()};
 line('vwap','#2354d9',1.6);line('ema20','#6b4fe0',1.4);line('ema9','#e0861a',1.4);
 bars.forEach((b,i)=>{const up=b.c>=b.o,col=up?'#0a8a5f':'#cf2c46';g.strokeStyle=col;g.fillStyle=col;g.lineWidth=1;
  g.beginPath();g.moveTo(x(i),y(b.h));g.lineTo(x(i),y(b.l));g.stroke();
  const top=y(Math.max(b.o,b.c)),h=Math.max(1,Math.abs(y(b.o)-y(b.c)));g.fillRect(x(i)-bw/2,top,bw,h)});
 if(c.live!=null){const yy=y(c.live);g.setLineDash([2,3]);g.strokeStyle='#0d2145';g.lineWidth=1;g.beginPath();g.moveTo(L,yy);g.lineTo(L+pw,yy);g.stroke();g.setLineDash([]);
  g.fillStyle='#0d2145';g.fillRect(L+pw+2,yy-9,R-4,18);g.fillStyle='#fff';g.textAlign='left';g.textBaseline='middle';g.fillText(fmt(c.live),L+pw+5,yy)}
 // paper trades: entry arrow, stop and target while open, the path and result when closed
 const idxOf=t=>{if(t<bars[0].t)return 0;for(let i=bars.length-1;i>=0;i--)if(t>=bars[i].t)return i>=bars.length-1&&t>=bars[i].t+300?bars.length:i;return 0};
 const short=r=>{r=String(r||'');return r.length>18?r.slice(0,17)+'…':r};
 for(const t of trs){
  const xi=x(idxOf(t.openedAt)),open=t.status==='OPEN',won=t.r!=null&&t.r>0,col=open?'#6b4fe0':(won?'#0a8a5f':'#cf2c46');
  if(open){
   for(const [v,cc,lb] of [[t.stop,'#cf2c46','stop'],[t.target,'#0a8a5f','target'],[t.trailStop,'#d98a00','trailing stop']])if(v!=null&&v>lo&&v<hi){g.setLineDash([4,3]);g.strokeStyle=cc;g.lineWidth=1.2;g.beginPath();g.moveTo(xi,y(v));g.lineTo(L+pw,y(v));g.stroke();g.setLineDash([]);g.fillStyle=cc;g.textAlign='right';g.textBaseline='bottom';g.fillText(lb+' '+fmt(v),L+pw-4,y(v)-2)}
  }else if(t.exit!=null){
   const xe=x(idxOf(t.closedAt||t.openedAt));g.strokeStyle=col;g.lineWidth=2;g.beginPath();g.moveTo(xi,y(t.entry));g.lineTo(xe,y(t.exit));g.stroke();
   g.fillStyle=col;g.beginPath();g.arc(xe,y(t.exit),4.5,0,Math.PI*2);g.fill();
   g.textAlign='left';g.textBaseline='top';g.fillText((t.r>0?'+':'')+(t.r==null?'':t.r.toFixed(2)+'R')+' '+short(t.outcome),xe+7,y(t.exit)+4);
  }
  const ye=y(t.entry);g.fillStyle=col;g.strokeStyle='#fff';g.lineWidth=1.2;g.beginPath();g.moveTo(xi,ye-11);g.lineTo(xi-7,ye+3);g.lineTo(xi+7,ye+3);g.closePath();g.fill();g.stroke();
  g.fillStyle=col;g.textAlign='left';g.textBaseline='bottom';g.fillText((t.direction==='PE'?'BUY PUT':'BUY CALL')+' · '+short(t.rule),xi+9,ye-9);
 }
 if(hover>=0&&hover<bars.length){g.strokeStyle='rgba(13,33,69,.35)';g.setLineDash([3,3]);g.beginPath();g.moveTo(x(hover),T);g.lineTo(x(hover),T+ph);g.stroke();g.setLineDash([])}
 geo={x,step,n:bars.length,L,pw};
}
cv.addEventListener('mousemove',e=>{
 if(!cur||!geo)return;const r=cv.getBoundingClientRect(),px=e.clientX-r.left;
 const i=Math.round((px-geo.L)/geo.step-1);
 if(i<0||i>=geo.n){hover=-1;tip.style.display='none';draw();return}
 hover=i;draw();const b=cur.chart.bars[i];
 tip.innerHTML=`<b>${hhmm(b.t)}</b> &nbsp; O ${fmt(b.o)} H ${fmt(b.h)} L ${fmt(b.l)} C ${fmt(b.c)}<br>VWAP ${fmt(b.vwap)} &nbsp; EMA9 ${fmt(b.ema9)} &nbsp; EMA20 ${fmt(b.ema20)}`;
 tip.style.display='block';const tw=tip.offsetWidth;tip.style.left=Math.min(Math.max(4,px-tw/2),r.width-tw-4)+'px';tip.style.top='6px';
});
cv.addEventListener('mouseleave',()=>{hover=-1;tip.style.display='none';draw()});
window.addEventListener('resize',draw);
$('sym').addEventListener('change',()=>{cur=null;refresh()});
loadList().then(refresh);setInterval(refresh,5000);setInterval(loadList,60000);
})();
