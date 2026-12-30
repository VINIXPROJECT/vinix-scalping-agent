/* Natural Gas Mini-2: its own paper trader for NATURALGASMINI on 2-hour candles. It reads and shows; its buttons only stop and start paper trades. */
(()=>{'use strict';
 const K=window.VxCommodityKit;if(!K)return;const {el,badge,fact,button,table,get,px,inr,plus,tone,when}=K,API='/api/v1/commodity/ng2',NA='Not known';
 const node=el('div','cm'),head=el('section','panel cmhead'),now=el('section','panel'),checks=el('section','panel'),openBox=el('section','panel'),done=el('section','panel'),past=el('section','panel'),left=el('section','panel'),how=el('section','panel');
 node.append(head,now,checks,openBox,done,past,left,how);head.append(el('p','cmnote','Loading'));
 let D=null,on=false,timer=0,busy=false,misses=0,note='';
 const num=v=>el('span','cmnum '+tone(v),plus(v)),side=s=>s==='BUY'?badge('Buy','good'):badge('Sell','bad');
 const steps=l=>el('ul','cmsteps',...(l||[]).map(c=>el('li',c.ok?'yes':'no',el('i',null,c.ok?'✓':'✕'),el('b',null,c.name),el('span',null,c.text))));
 const post=async(u,b)=>{b.disabled=true;const d=await get(API+u,{method:'POST'});note=d?'':'That did not work. Try again.';if(d&&d.name)D=d;b.disabled=false;paint()};
 function paint(){
  if(!on)return;if(!D){if(misses>1)head.replaceChildren(el('p','cmwarn','The app does not answer. Trying again.'));return}
  const c=D.candle,R=D.rules;
  head.replaceChildren(el('h2',null,D.name,' ',badge('Paper only','')),el('p','cmnote',`${D.symbol}, ${R.frame/60}-hour candles. Its own trades: the normal Natural Gas Mini is not changed and its results are kept apart.`),
   el('dl','cmfacts two',fact('State',D.on?'On':'Off'),fact('Now',D.note||NA),fact('Price',D.price==null?NA:px(D.price)),fact('Exchange',D.trading?'Open':'Closed')),
   ...(D.problem?[el('p','cmwarn',D.problem)]:[]),...(note?[el('p','cmwarn',note)]:[]),
   D.on?button('Stop new paper trades',e=>post('/off',e.target)):button('Start paper trades',e=>post('/on',e.target)),
   el('p','cmnote',D.on?'Stopping keeps an open trade watched until it ends.':'No new trades while it is off.'));
  now.replaceChildren(el('h2',null,'Last finished 2-hour candle'),c?el('dl','cmfacts',fact('Candle',`${when(c.at)} to ${when(c.end)}`),fact('Close',px(c.close)),fact('Upper band',px(c.upper)),fact('Middle',px(c.middle)),fact('Lower band',px(c.lower)),
    fact('Supertrend',c.supertrend==null?NA:px(c.supertrend)+(c.green?' (green)':' (red)'),c.green?'good':'bad'),fact('Candles loaded',String(c.count))):el('p','cmnote','No 2-hour candles yet. Log in to Upstox; they load within a minute.'));
  const sig=(t,s)=>el('div',null,el('h3',null,t,' ',s&&s.fired?badge('Signal','good'):badge('No signal','')),el('p','cmnote',s?s.text:NA),steps(s&&s.checks));
  checks.replaceChildren(el('h2',null,'Checks on that candle'),sig('Buy',D.buy),sig('Sell',D.sell));
  const t=D.open;openBox.replaceChildren(el('h2',null,'Open paper trade'),t?el('div',null,el('dl','cmfacts',fact('Side',side(t.side)),fact('Why',t.why),fact('Contract',t.contract),fact('Entry',`${px(t.entry)} at ${when(t.openedAt)}`),fact('Price',px(t.last)),
    fact('Now',num(((t.side==='BUY'?1:-1)*(t.last-t.entry))*250*t.lots)),fact('Exit',t.side==='BUY'?(t.armed?'Upper band, or a 2-hour close below the Supertrend':`Upper band, or a 2-hour close below ${px(t.floor)} (the touch candle's low) until a close above the Supertrend`):'Lower band, or a 2-hour close above the Supertrend'))):el('p','cmnote','None. One position at a time.'));
  const T=D.total;done.replaceChildren(el('h2',null,'Paper trades'),el('dl','cmfacts',fact('Trades',String(T.trades)),fact('Won',String(T.won)),fact('Lost',String(T.lost)),fact('Result after costs',num(T.netInr))),
   D.trades.length?table(['In','Side','Why','Entry','Exit','Out','Reason','After costs'],D.trades.map(x=>[when(x.openedAt),side(x.side),x.why,px(x.entry),px(x.exit),when(x.closedAt),x.reason+(x.atClose?' (candle price)':''),num(x.netInr)]),'Paper trades'):el('p','cmnote','Shows after the first finished trade.'));
  const P=D.pastTotal||{};past.replaceChildren(el('h2',null,'Past test'),el('p','cmnote',P.trades==null?'Runs when the candles are loaded.':`The same rules over the loaded candles${P.from?`, ${when(P.from)} to ${when(P.to)}`:''}: in and out at candle prices, one lot, after costs. A look back, not a promise.`),
   ...(P.trades!=null?[el('dl','cmfacts',fact('Trades',String(P.trades)),fact('Won',String(P.won)),fact('Lost',String(P.lost)),fact('Result after costs',num(P.netInr)))]:[]),
   ...((D.past||[]).length?[table(['In','Side','Why','Entry','Out','Exit','Reason','After costs'],D.past.map(x=>[when(x.in),side(x.side),x.why,px(x.entry),x.out?when(x.out):'Open',px(x.exit),x.reason,x.out?num(x.netInr):'–']),'Past test')]:[]));
  left.replaceChildren(el('h2',null,'Signals not traded'),(D.missed||[]).length?table(['Candle','Side','Why','Reason'],D.missed.map(x=>[when(x.at),side(x.side),x.why,x.reason]),'Signals not traded'):el('p','cmnote','None so far.'));
  how.replaceChildren(el('h2',null,'How it works'),el('ol','cmplain',...[`Every number comes from finished ${R.frame/60}-hour candles of ${D.symbol}: Bollinger Bands ${R.bb} and ${R.mult}, Supertrend ${R.factor} with ATR ${R.atr}.`,
   'Buy when the low touched the lower band and the candle closed green, back above the band. Or buy when the Supertrend turned green and the candle closed above it.',
   'A buy ends when price touches the upper band, or when a 2-hour candle closes below the Supertrend. A buy from the lower band starts below a red Supertrend, so until a candle closes above the line it ends on a close below the touch candle\'s low.',
   'Sell only when all three happen on one candle: the high touched the upper band, the candle closed red back below the band, and it closed below a red Supertrend.',
   'A sell ends when price touches the lower band, or when a 2-hour candle closes above the Supertrend.',
   `One position at a time, one lot, paper only. A signal is only taken within ${R.late} minutes of the candle's close, at the live price.`].map(x=>el('li',null,x))));
 }
 async function tick(){if(busy||!on)return;busy=true;try{const d=await get(API);if(d&&d.name){D=d;misses=0}else misses++}finally{busy=false}if(!on)return;paint();clearTimeout(timer);timer=setTimeout(tick,misses?Math.min(30000,2000*2**misses):5000)}
 window.VxNatGas2={node,start(){if(on)return;on=true;tick()},stop(){on=false;clearTimeout(timer)}};
})();
