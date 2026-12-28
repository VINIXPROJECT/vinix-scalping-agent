"""Offline research candidate only. Never writes approved.json or enables trading."""
import argparse
import json
from pathlib import Path
import numpy as np
from xgboost import XGBClassifier
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import brier_score_loss

FEATURES = ['flowKnown','flowGroups','flowDelta1m','flowNetRR','futBuyEdge','futVwapPct','futBook','futDelta5m','zoneBehind','zoneQuality','zoneAhead','daysToExpiry']

def train(folder, strategy):
    rows = list({r['id']: r for r in json.loads((folder/'trades.json').read_text()) if r['strategy']==strategy}.values())
    rows.sort(key=lambda r:r['created'])
    days=sorted({r['day'] for r in rows})
    if len(rows)<500 or len(days)<30:
        print(f'Collecting: {len(rows)}/500 trades, {len(days)}/30 days'); return
    a,b=days[int(len(days)*.6)],days[int(len(days)*.8)]
    groups=[[r for r in rows if r['day']<a and r['closed']<next(x['created'] for x in rows if x['day']==a)], [r for r in rows if a<=r['day']<b and r['closed']<next(x['created'] for x in rows if x['day']==b)], [r for r in rows if r['day']>=b]]
    def arrays(g):
        x=np.array([[r['facts'].get(k) for k in FEATURES] for r in g],dtype=float)
        z=np.array([r['netR'] for r in g]); y=(z>0).astype(int)
        if len(g)<30 or len(set(y))<2 or not np.isfinite(z).all(): raise ValueError('Insufficient verified outcomes in split')
        return x,z,y
    (x,z,y),(v,vz,vy),(t,tz,ty)=map(arrays,groups)
    model=XGBClassifier(n_estimators=40,max_depth=2,learning_rate=.05,random_state=42,n_jobs=1)
    model.fit(x,y)
    cal=LogisticRegression().fit(model.predict_proba(v)[:,1,None],vy)
    prob=cal.predict_proba(model.predict_proba(t)[:,1,None])[:,1]
    selected=tz[prob>=.6]
    report={'strategy':strategy,'schema':'orderflow-v1','features':FEATURES,'splits':[len(g) for g in groups],'testBrier':float(brier_score_loss(ty,prob)),'baselineBrier':float(brier_score_loss(ty,np.full(len(ty),y.mean()))),'testMeanR':float(tz.mean()),'selectedTrades':len(selected),'selectedMeanR':float(selected.mean()) if len(selected) else None,'status':'RESEARCH_ONLY','calibration':{'coef':float(cal.coef_[0,0]),'intercept':float(cal.intercept_[0])}}
    out=folder/strategy.replace('Lab: Flow research ','').replace(' ','_');out.mkdir(exist_ok=True)
    model.save_model(str(out/'candidate.json'));(out/'validation.json').write_text(json.dumps(report,indent=2));print(json.dumps(report,indent=2))

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--folder',type=Path,default=Path('data/local-ml/orderflow'));p.add_argument('--strategy',default='paired');args=p.parse_args()
    allowed={'paired','ORDER_BLOCK_RETEST','CVD_DIVERGENCE','FLOW_MOMENTUM','VWAP_FLOW_RECLAIM','POC_BREAKOUT','LIQUIDITY_SWEEP','FLOW_REVERSAL','FLOW_ABSORPTION'}
    if args.strategy not in allowed:p.error('Unknown strategy')
    train(args.folder,'Lab: Flow research '+args.strategy)
