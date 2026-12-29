"""Offline research candidate only. Never writes approved.json or enables trading."""
import argparse
import json
import hashlib
from train_local import write, metrics, dump_trees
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
    model=XGBClassifier(n_estimators=40,max_depth=2,learning_rate=.05,random_state=42,n_jobs=1,base_score=.5)
    model.fit(x,y)
    cal=LogisticRegression().fit(model.predict(v, output_margin=True)[:,None],vy)
    prob=cal.predict_proba(model.predict(t, output_margin=True)[:,None])[:,1]
    selected=tz[prob>=.6]
    report={'strategy':strategy,'schema':'orderflow-v2','features':FEATURES,'splits':[len(g) for g in groups],'testBrier':float(brier_score_loss(ty,prob)),'baselineBrier':float(brier_score_loss(ty,np.full(len(ty),y.mean()))),'testMeanR':float(tz.mean()),'selectedTrades':len(selected),'selectedMeanR':float(selected.mean()) if len(selected) else None,'status':'RESEARCH_ONLY','calibration':{'coef':float(cal.coef_[0,0]),'intercept':float(cal.intercept_[0])}}
    report['checks'] = {'enoughSelected': len(selected)>=20, 'betterBrier': report['testBrier']<report['baselineBrier'], 'positiveImprovement': len(selected)>0 and selected.mean()>max(0,tz.mean()), 'profitFactor': len(selected)>0 and (metrics(selected)['profitFactor'] is None or metrics(selected)['profitFactor']>=1.2)}
    report['checks'] = {k: bool(v) for k,v in report['checks'].items()}
    # Expanding-window validation inside the pre-test dates only.
    folds=[]
    for end in range(12, int(len(days)*.8)+1, 4):
        fit_end, cal_end = days[end-8], days[end-4]
        end_day=days[end] if end<len(days) else '9999'
        def subset(lo,hi):
            return [r for r in rows if lo<=r['day']<hi and r['closed'][:10]<hi]
        try:
            fx,fz,fy=arrays(subset('0',fit_end)); cx,cz,cy=arrays(subset(fit_end,cal_end)); tx,tz0,ty0=arrays(subset(cal_end,end_day))
        except ValueError:
            continue
        fm=XGBClassifier(n_estimators=40,max_depth=2,learning_rate=.05,random_state=42,n_jobs=1,base_score=.5).fit(fx,fy)
        fc=LogisticRegression().fit(fm.predict(cx,output_margin=True)[:,None],cy)
        fp=fc.predict_proba(fm.predict(tx,output_margin=True)[:,None])[:,1]
        folds.extend(tz0[fp>=.6].tolist())
    report['walkForward']=metrics(np.asarray(folds))
    report['checks']['walkForwardPositive']=len(folds)>=20 and sum(folds)>0
    report['passesScreen'] = all(report['checks'].values())
    report['version'] = 'flow-' + hashlib.sha256(json.dumps(rows,sort_keys=True).encode()).hexdigest()[:12]
    out=folder/strategy.replace('Lab: Flow research ','').replace(' ','_');out.mkdir(exist_ok=True)
    (out/'models').mkdir(exist_ok=True)
    model.save_model(str(out/'models'/ (report['version']+'.json')))
    portable=dict(schema='orderflow-v2',version=report['version'],intercept=0,trees=dump_trees(model),calibrationA=float(cal.coef_[0,0]),calibrationB=float(cal.intercept_[0]),winR=float(z[z>0].mean()),lossR=float(-z[z<=0].mean()),samples=len(rows),validation={'passesScreen':report['passesScreen'],'strategy':strategy,'features':FEATURES})
    write(out/'candidate.json', portable)
    write(out/'models'/(report['version']+'-portable.json'), portable)
    write(out/'validation.json', report);print(json.dumps(report,indent=2)); return report

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--folder',type=Path,default=Path('data/local-ml/orderflow'));p.add_argument('--strategy',default='paired');args=p.parse_args()
    allowed={'paired','ORDER_BLOCK_RETEST','CVD_DIVERGENCE','FLOW_MOMENTUM','VWAP_FLOW_RECLAIM','POC_BREAKOUT','LIQUIDITY_SWEEP','FLOW_REVERSAL','FLOW_ABSORPTION','THREE_OF_FIVE','THREE_OF_FIVE_5M','ROLLING_FOUR_OF_FIVE','FOUR_OF_FIVE_15S','FOUR_OF_FIVE_30S','FOUR_OF_FIVE_45S','FOUR_OF_FIVE_DEPTH'}
    if args.strategy not in allowed:p.error('Unknown strategy')
    train(args.folder,'Lab: Flow research '+args.strategy)
