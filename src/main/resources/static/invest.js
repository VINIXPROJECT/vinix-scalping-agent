/* Stock ideas card on the Crew page: status of the after-close scan, a Scan now button, and the latest ideas sent to Telegram. */
(()=>{
const host=document.getElementById('investBar');if(!host)return;
const esc=s=>String(s==null?'':s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));
const rs=v=>'₹'+Number(v).toLocaleString('en-IN',{maximumFractionDigits:2});
const pc=(a,b)=>{const p=(a/b-1)*100;return (p>=0?'+':'')+p.toFixed(1)+'%'};
host.innerHTML=`<section class="modecard" aria-label="Stock ideas">
 <div class="modehead"><strong>Stock ideas to Telegram</strong><span id="invNow" class="muted"></span></div>
 <p class="modetext" id="invText"></p>
 <div class="modeactions" style="margin-top:10px"><button type="button" id="invScan" class="primary">Scan all stocks now</button><button type="button" id="invStop">Stop</button></div>
 <p id="invErr" class="alert" role="alert"></p>
 <ul id="invIdeas" class="modeitems"></ul>
</section>`;
const $=id=>document.getElementById(id);
function paint(d){
 $('invNow').textContent=d.running?d.phase:(d.finishedAt?'Last scan: '+new Date(d.finishedAt).toLocaleString('en-IN'):'Waiting for the first scan');
 const bits=[];
 bits.push('Automatic: once each weekday evening after 4:30 PM the agent reads every NSE stock, shortlists uptrends and penny stocks under ₹'+d.pennyMaxPrice+', and the AI analyst checks the business and news'+(d.webSearch?' on the web':' (numbers only: add an Anthropic key for web search)')+'.');
 bits.push('Only stocks the AI rates BUY at '+d.minConfidence+'%+ confidence are sent. On a day with none, nothing is sent. It never places orders.');
 if(d.stocksTotal)bits.push('This scan: read '+d.stocksRead+' of '+d.stocksTotal+' stocks, '+d.qualityShortlist+' quality and '+d.pennyShortlist+' penny on the shortlist, '+d.aiChecked+' checked by the AI, '+d.sentThisScan+' sent. AI calls today: '+d.aiCallsToday+' of '+d.aiCallsMax+'.');
 if(!d.aiReady)bits.push('No AI key set: the scan cannot run.');
 if(!d.telegramReady)bits.push('Telegram is not set up: ideas will only show here.');
 $('invText').textContent=bits.join(' ');
 $('invErr').textContent=d.error||'';
 $('invScan').disabled=d.running;$('invStop').disabled=!d.running;
 $('invIdeas').innerHTML=(d.ideas||[]).slice(0,10).map(i=>`<li><b>${esc(i.symbol)}</b> <span class="pill ${i.kind==='PENNY'?'':'on'}">${i.kind==='PENNY'?'penny':'uptrend'}</span> ${esc(rs(i.price))} · near target ${esc(rs(i.target1))} (${pc(i.target1,i.price)}) · stop ${esc(rs(i.stop))} · AI ${i.confidence}%<span class="muted"> ${esc(i.date)}. ${esc(i.thesis)}</span></li>`).join('')||'<li class="muted">No ideas sent yet.</li>';
}
async function load(){try{const r=await fetch('/api/v1/invest',{cache:'no-store'});if(r.ok)paint(await r.json())}catch(e){}}
async function post(p){try{const r=await fetch('/api/v1/invest/'+p,{method:'POST'});if(r.ok)paint(await r.json())}catch(e){}}
$('invScan').onclick=()=>post('scan');$('invStop').onclick=()=>post('stop');
load();setInterval(load,5000);
})();
