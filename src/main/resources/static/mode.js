/* VINIX trading mode: one three-way switch (Paper / Semi-automatic / Fully automatic). Talks to /api/v1/mode. */
(()=>{
const host=document.getElementById('modeBar');if(!host)return;
const WHAT={
 PAPER:{name:'Paper',tag:'No real orders',text:'Agents find and judge trades and follow every one on paper. Nothing is sent to Upstox. This is the safe default and where every restart starts.'},
 SEMI:{name:'Semi-automatic',tag:'You approve',text:'Real orders are on. Each suggestion waits for your Approve (60 seconds) before an order is sent. The AI only advises.'},
 FULL:{name:'Fully automatic',tag:'Agents place real orders',text:'Real orders are on and the agents approve and place them end to end, inside the same risk limits, safety checks and daily loss stop. The AI judge starts placing orders only once its own paper record is proven; until then it advises. Expiry-day cheap calls are armed for today.'}
};
let cur=null,pending=null,busy=false;
const esc=s=>String(s==null?'':s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
host.innerHTML=`<section class="modecard" aria-label="Trading mode">
 <div class="modehead"><strong>Trading mode</strong><span id="modeNow" class="muted"></span></div>
 <div class="seg" role="group" aria-label="Choose trading mode">
  <button type="button" data-m="PAPER">Paper<small>no real orders</small></button>
  <button type="button" data-m="SEMI">Semi-automatic<small>you approve</small></button>
  <button type="button" data-m="FULL">Fully automatic<small>real orders, no approval</small></button>
 </div>
 <p id="modeText" class="modetext"></p>
 <div id="modeConfirm" class="modeconfirm" hidden>
  <p id="modeAsk"></p>
  <label class="modechk"><input type="checkbox" id="modeElig"> My Upstox account may place API orders from this computer</label>
  <div class="modeactions"><button type="button" id="modeGo" class="primary">Yes, allow real orders</button><button type="button" id="modeNo">Cancel</button></div>
 </div>
 <p id="modeErr" class="alert" role="alert"></p>
 <ul id="modeItems" class="modeitems"></ul>
</section>`;
const $=id=>document.getElementById(id);
function paint(d){cur=d;const m=d.mode;
 host.querySelectorAll('.seg button').forEach(b=>{const on=b.dataset.m===m;b.classList.toggle('on',on);b.setAttribute('aria-pressed',on);b.disabled=busy});
 $('modeNow').textContent=m==='CUSTOM'?'Custom: switches were set by hand':'Now: '+(d.label||'');
 const w=WHAT[m];$('modeText').textContent=w?w.text:'Some switches were set one by one in the advanced panels. Pick a mode above to put them all in step.';
 $('modeItems').innerHTML=(d.items||[]).map(i=>`<li><b>${esc(i.name)}</b> <span class="pill ${/ON|places|armed today|agent/.test(i.state)?'on':''}">${esc(i.state)}</span><span class="muted"> ${esc(i.detail)}</span></li>`).join('')+(d.startNote?`<li class="modenote">${esc(d.startNote)}. It retries every minute.</li>`:'')+((d.notes||[]).map(n=>`<li class="modenote">${esc(n)}</li>`).join(''));}
async function load(){try{const r=await fetch('/api/v1/mode',{cache:'no-store'});if(r.ok)paint(await r.json())}catch(e){}}
async function send(to,word,elig){busy=true;$('modeErr').textContent='';try{
 const r=await fetch('/api/v1/mode?to='+to+'&confirm='+encodeURIComponent(word||'')+'&eligible='+(elig?'true':'false'),{method:'POST'});
 const j=await r.json().catch(()=>({}));if(!r.ok)throw new Error(j.message||j.error||('Could not switch ('+r.status+')'));paint(j);$('modeConfirm').hidden=true;pending=null;
 if(window.refreshBrokerAccount)try{window.refreshBrokerAccount()}catch(e){}
 }catch(e){$('modeErr').textContent=e.message}finally{busy=false;if(cur)paint(cur)}}
host.querySelectorAll('.seg button').forEach(b=>b.onclick=()=>{const to=b.dataset.m;if(cur&&cur.mode===to)return;$('modeErr').textContent='';
 if(to==='PAPER'){send('PAPER');return}
 pending=to;$('modeAsk').textContent='Turn on '+WHAT[to].name+'? '+WHAT[to].text;$('modeElig').checked=false;$('modeConfirm').hidden=false;$('modeElig').focus()});
$('modeNo').onclick=()=>{pending=null;$('modeConfirm').hidden=true};
$('modeGo').onclick=()=>{if(!pending)return;if(!$('modeElig').checked){$('modeErr').textContent='Tick the box to confirm your Upstox account may place API orders.';return}send(pending,'LIVE',true)};
load();setInterval(load,10000);window.refreshTradingMode=load;
})();
