/* Independent decision-provider controls. Text-only rendering of server-provided values. */
(()=>{
 const settings={index:{title:'Index Options',url:'/api/v1/ai-trader/brain'},commodity:{title:'Commodity',url:'/api/v1/commodity/provider'}};
 function build(host){if(host.dataset.providerMounted)return;const cfg=settings[host.dataset.providerMarket];if(!cfg)return;host.dataset.providerMounted='1';
  const title=document.createElement('strong');title.textContent=cfg.title+' decision provider';const status=document.createElement('small'),error=document.createElement('small');error.setAttribute('role','alert');
  const buttons=document.createElement('div');buttons.className='brainsw';let busy=false,version=0,current=null;
  const choices=['OWN','CLAUDE'].map((v,i)=>{const b=document.createElement('button');b.type='button';b.textContent=['Own Agents','Claude'][i];b.disabled=true;b.setAttribute('aria-pressed','false');b.onclick=()=>change(v);buttons.append(b);return [v,b]});host.append(title,buttons,status,error);
  function paint(d){current=d;for(const [v,b] of choices){b.disabled=busy||(v!=='OWN'&&!d.claudeReady&&d.brain!==v);b.setAttribute('aria-pressed',String(d.brain===v))}const u=d.usage?.[host.dataset.providerMarket];status.textContent=`${d.brain} • ${d.mode||'—'} • ${d.model||'—'}${u?` • ${u.attempts}/${d.usage[host.dataset.providerMarket+'Limit']} paid attempts • ${u.failures} failures • ${u.inputTokens||0}/${u.outputTokens||0} in/out tokens • estimated API cost ${d.usage?.estimatedUsd==null?'unavailable':('USD '+d.usage.estimatedUsd.toFixed(4))} (both desks)`:''}`;error.textContent=d.problem||d.apiError||d.lastError||''}
  async function get(){const n=++version;try{const r=await fetch(cfg.url,{cache:'no-store'});if(!r.ok)throw Error('HTTP '+r.status);const d=await r.json();if(n===version&&!busy)paint(d)}catch(e){if(n===version&&!busy)error.textContent='Provider status unavailable: '+e.message}}
  async function change(v){if(busy||!current||v===current.brain)return;if(v!=='OWN'&&!confirm(`Enable ${v} for ${cfg.title} only? Paid API requests may be made; trading mode does not turn on automatically.`))return;busy=true;++version;paint(current);try{const r=await fetch(cfg.url+'?value='+encodeURIComponent(v),{method:'POST'});const d=await r.json().catch(()=>({}));if(!r.ok)throw Error(d.message||'HTTP '+r.status);busy=false;paint(d)}catch(e){busy=false;paint(current);error.textContent='Provider change failed: '+e.message}finally{busy=false;get()}}
  get();const timer=setInterval(()=>{if(!host.isConnected){clearInterval(timer);return}if(!busy)get()},10000);
 }
 function scan(){document.querySelectorAll('[data-provider-market]').forEach(build)}scan();new MutationObserver(scan).observe(document.body,{childList:true,subtree:true});
})();
