"""Train a candidate model for the local paper scalper. Never writes approved.json: a person approves a model by copying it.

What it writes into the model folder:
  candidate.json          the newest candidate
  validation.json         its test report
  models/<version>.json   every candidate ever trained, with its report inside
  history.json            one line per candidate, oldest first

The normal scalper: python scripts/train_local.py
A test rule:        python scripts/train_local.py --strategy vwap   (or ema, cross)
Each rule needs its own 200 checked trades on 20 days; trades of different rules are never mixed.
"""
import argparse
import hashlib
import json
import os
import time
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import brier_score_loss
from xgboost import XGBClassifier

MIN_TRADES, MIN_DAYS = 200, 20
LAB = 'lab-features-v1'      # the VWAP and EMA test rules: own folder, own trades, own model
MIN_TRADES_V2 = 800          # the longer list of facts needs far more trades
FOLDS = 4
MIN_SELECTED, MIN_PROFIT_FACTOR = 20, 1.2


def read_rows(path):
    raw = path.read_bytes()
    rows = list({r['id']: r for r in json.loads(raw)}.values())
    rows.sort(key=lambda r: r['created'])
    return raw, rows


def read_dataset(directory):
    raw, rows = read_rows(directory / 'trades.json')
    return raw, rows, sorted({r['created'][:10] for r in rows})


def vector(row, schema):
    x = list(row['x'])
    if schema in ('scalp-features-v2', LAB):
        x += list(row.get('extra') or [None] * 10)
    if schema == LAB:
        x += list(row.get('flow') or [None] * 6)
    return [np.nan if v is None else float(v) for v in x]


def arrays(group, schema, least=30):
    x = np.array([vector(r, schema) for r in group], dtype=np.float32)
    z = np.array([r['netR'] for r in group], dtype=float)
    y = (z > 0).astype(int)
    if len(group) < least or len(set(y)) < 2:
        raise ValueError('Insufficient outcomes in chronological split')
    return x, z, y


def metrics(z):
    """Money figures in units of the risk, in the order the trades happened."""
    z = np.asarray(z, dtype=float)
    if len(z) == 0:
        return {'trades': 0}
    won, lost = float(z[z > 0].sum()), float(-z[z <= 0].sum())
    curve = np.concatenate([[0.0], np.cumsum(z)])
    return {'trades': len(z), 'winRate': float((z > 0).mean()), 'netR': float(z.sum()), 'meanR': float(z.mean()),
            'profitFactor': None if lost == 0 else won / lost, 'maxDrawdownR': float((np.maximum.accumulate(curve) - curve).max())}


def by_group(rows, key):
    out = {}
    for name in sorted({str(r.get(key)) for r in rows}):
        out[name] = metrics([r['netR'] for r in rows if str(r.get(key)) == name])
    return out


def fit(train, calibrate, schema, extra=None):
    """Model on the training days, chances corrected on the days after it. extra = left-out setups from the training days, at half weight."""
    x, z, y = arrays(train, schema)
    w = np.ones(len(y))
    if extra:
        ex = np.array([vector(r, schema) for r in extra], dtype=np.float32)
        ey = (np.array([r['netR'] for r in extra]) > 0).astype(int)
        x, y, w = np.vstack([x, ex]), np.concatenate([y, ey]), np.concatenate([w, np.full(len(ey), .5)])
    m = XGBClassifier(n_estimators=40, max_depth=2, learning_rate=.08, n_jobs=1, random_state=42, base_score=.5, eval_metric='logloss')
    m.fit(x, y, sample_weight=w)
    xc, _, yc = arrays(calibrate, schema, 20)
    cal = LogisticRegression().fit(m.predict(xc, output_margin=True).reshape(-1, 1), yc)
    win, loss = float(z[z > 0].mean()), float(-z[z <= 0].mean())
    if not np.isfinite(win) or not np.isfinite(loss) or win <= 0 or loss <= 0:
        raise ValueError('Invalid win/loss estimates')
    return m, cal, win, loss, x, (z > 0).mean()


def judge(model, rows, schema):
    m, cal, win, loss = model[:4]
    x = np.array([vector(r, schema) for r in rows], dtype=np.float32)
    prob = cal.predict_proba(m.predict(x, output_margin=True).reshape(-1, 1))[:, 1]
    return prob, prob * win - (1 - prob) * loss > 0


def between(rows, first, last):
    """Trades that both started and ended inside [first, last)."""
    return [r for r in rows if first <= r['created'][:10] and r['created'][:10] < last and r['closed'][:10] < last]


def walk_forward(rows, days, schema):
    """Train on the past, test on the next stretch, move on. Every trade here is judged by a model that had not seen it."""
    folds, chosen, everything = [], [], []
    start = int(len(days) * .5)
    step = max(1, (len(days) - start) // FOLDS)
    for k in range(FOLDS):
        a = start + k * step
        b = len(days) if k == FOLDS - 1 else a + step
        if a >= len(days):
            break
        past, c = days[:a], int(a * .75)
        end = '9999' if b >= len(days) else days[b]
        test = between(rows, days[a], end)
        try:
            model = fit(between(rows, '0', past[c]), between(rows, past[c], days[a]), schema)
        except (ValueError, IndexError) as e:
            folds.append({'from': days[a], 'skipped': str(e)})
            continue
        if not test:
            continue
        _, take = judge(model, test, schema)
        z = np.array([r['netR'] for r in test])
        chosen += list(z[take])
        everything += list(z)
        folds.append({'from': days[a], 'all': metrics(z), 'chosen': metrics(z[take])})
    return {'folds': folds, 'all': metrics(everything), 'chosen': metrics(chosen)}


def dump_trees(m):
    trees = []
    for dump in m.get_booster().get_dump(dump_format='json'):
        nodes = []

        def visit(n):
            i = len(nodes)
            nodes.append(None)
            if 'leaf' in n:
                nodes[i] = dict(feature=-1, threshold=0, yes=0, no=0, missing=0, leaf=n['leaf'])
            else:
                children = {c['nodeid']: visit(c) for c in n['children']}
                nodes[i] = dict(feature=int(n['split'][1:]), threshold=n['split_condition'], yes=children[n['yes']],
                                no=children[n['no']], missing=children[n['missing']], leaf=0)
            return i
        visit(json.loads(dump))
        trees.append(nodes)
    return trees


def write(path, obj):
    tmp = path.with_name(path.name + '.tmp')
    tmp.write_text(json.dumps(obj, allow_nan=False), encoding='utf-8')
    os.replace(tmp, path)


def train(directory, dataset=None, schema='scalp-features-v1', use_skipped=False):
    raw, rows, days = dataset if dataset is not None else read_dataset(directory)
    if len(rows) < MIN_TRADES or len(days) < MIN_DAYS:
        raise ValueError(f'Need {MIN_TRADES} verified trades and {MIN_DAYS} UTC trading dates')
    if schema == 'scalp-features-v2' and len(rows) < MIN_TRADES_V2:
        raise ValueError(f'The longer list of facts needs {MIN_TRADES_V2} trades')
    a, b = days[int(len(days) * .6)], days[int(len(days) * .8)]
    skipped = read_rows(directory / 'skipped.json')[1] if (directory / 'skipped.json').exists() else []
    extra = between(skipped, '0', a) if use_skipped else None
    test = between(rows, b, '9999')
    model = fit(between(rows, '0', a), between(rows, a, b), schema, extra)
    m, cal, win, loss, x, base_rate = model
    _, zt, yt = arrays(test, schema)
    prob, take = judge(model, test, schema)
    picked = [r for r, t in zip(test, take) if t]
    score, plain = float(brier_score_loss(yt, prob)), float(brier_score_loss(yt, np.full(len(yt), base_rate)))
    forward = walk_forward(rows, days, schema)
    sel, all_ = metrics(zt[take]), metrics(zt)
    wf = forward['chosen']
    checks = {
        'enoughChosenTrades': sel['trades'] >= MIN_SELECTED,
        'chancesBetterThanAverage': score < plain,
        'betterThanTakingAll': sel['trades'] > 0 and sel['meanR'] > max(0, all_['meanR']),
        'profitFactor': sel['trades'] > 0 and (sel['profitFactor'] is None or sel['profitFactor'] >= MIN_PROFIT_FACTOR),
        'walkForwardMadeMoney': wf['trades'] >= MIN_SELECTED and wf['netR'] > 0,
    }
    left_out = between(skipped, b, '9999')
    report = {'schema': schema, 'trades': len(rows), 'days': len(days), 'usedSkippedForTraining': len(extra or []),
              'test': {'all': all_, 'chosen': sel, 'brier': score, 'brierOfPlainAverage': plain},
              'testChosenByFamily': by_group(picked, 'family'), 'testChosenByRegime': by_group(picked, 'regime'), 'testChosenByIndex': by_group(picked, 'symbol'),
              'allByFamily': by_group(rows, 'family'), 'allByRegime': by_group(rows, 'regime'), 'allByIndex': by_group(rows, 'symbol'),
              'walkForward': forward, 'checks': checks, 'passesScreen': all(checks.values()),
              # pretend results of setups the rules left out: shows what the rules may be missing, never counts as proof
              'skippedOpportunities': {'all': metrics([r['netR'] for r in left_out]), 'byCode': by_group(left_out, 'code')} if left_out else None}
    report = json.loads(json.dumps(report, default=lambda v: v.item()))
    version = 'xgb-' + hashlib.sha256(raw + schema.encode() + bytes([use_skipped])).hexdigest()[:12]
    out = dict(schema=schema, version=version, intercept=0, trees=dump_trees(m), calibrationA=float(cal.coef_[0, 0]), calibrationB=float(cal.intercept_[0]),
               winR=win, lossR=loss, samples=len(rows), created=datetime.now(timezone.utc).strftime('%Y-%m-%dT%H:%M:%SZ'), trainWinRate=float(base_rate),
               featureMean=[float(v) for v in np.nan_to_num(np.nanmean(x, axis=0))], featureStd=[float(v) for v in np.nan_to_num(np.nanstd(x, axis=0))],
               validation={'passesScreen': report['passesScreen'], 'testChosen': sel, 'walkForwardChosen': wf})
    (directory / 'models').mkdir(exist_ok=True)
    write(directory / 'models' / f'{version}.json', dict(out, report=report))
    write(directory / 'candidate.json', out)
    write(directory / 'validation.json', report)
    past = json.loads((directory / 'history.json').read_text(encoding='utf-8')) if (directory / 'history.json').exists() else []
    past = [h for h in past if h['version'] != version] + [dict(version=version, created=out['created'], schema=schema, trades=len(rows), passesScreen=report['passesScreen'],
                                                               testChosen=sel, walkForwardChosen=wf)]
    write(directory / 'history.json', past)
    return report


def log(message):
    print(f'[LOCAL-ML] {message}', flush=True)


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--dir', type=Path, default=Path('data/local-ml'))
    p.add_argument('--watch', action='store_true')
    p.add_argument('--interval', type=int, default=300)
    p.add_argument('--schema', choices=['v1', 'v2'], default='v1', help=f'v2 = also the extra facts, from {MIN_TRADES_V2} trades')
    p.add_argument('--use-skipped', action='store_true', help='also train (never test) on left-out setups, at half weight')
    p.add_argument('--strategy', choices=['scalper', 'vwap', 'ema', 'cross'], default='scalper', help='vwap, ema or cross = train that test rule on its own trades, in its own folder')
    a = p.parse_args()
    if a.interval <= 0:
        p.error('--interval must be greater than zero')
    lab = a.strategy != 'scalper'
    if lab and (a.use_skipped or a.schema != 'v1'):
        p.error('--schema and --use-skipped are for the normal scalper only')
    schema = LAB if lab else 'scalp-features-' + a.schema
    directory = (a.dir / a.strategy if lab else a.dir).resolve()
    last_trained = None
    log('Python training engine started')
    log(f'Dataset directory: {directory}')
    log(f'Watch mode: {a.watch}; PID: {os.getpid()}')
    try:
        while True:
            log(f'{time.strftime("%Y-%m-%d %H:%M:%S")} Checking training eligibility...')
            try:
                dataset = read_dataset(directory)
                _, rows, days = dataset
                log(f'Verified trades: {len(rows)}/{MIN_TRADES}')
                log(f'Trading dates: {len(days)}/{MIN_DAYS}')
                fingerprint = hashlib.sha256(json.dumps(rows, sort_keys=True, separators=(',', ':')).encode()).hexdigest()
                if len(rows) < MIN_TRADES or len(days) < MIN_DAYS:
                    log('Waiting for sufficient training data')
                elif fingerprint == last_trained and all((directory / n).exists() for n in ('candidate.json', 'validation.json')):
                    log('Dataset unchanged; skipping duplicate training')
                else:
                    log('Training candidate model...')
                    report = train(directory, dataset, schema, a.use_skipped)
                    last_trained = fingerprint
                    log('Validation screen: ' + ('PASS' if report['passesScreen'] else 'FAIL ' + ', '.join(k for k, v in report['checks'].items() if not v)))
                    log('No model promoted. To approve one, copy candidate.json to approved.json yourself.')
            except FileNotFoundError as e:
                log(f'Waiting for required file: {e.filename}')
            except (ValueError, OSError, KeyError, TypeError) as e:
                log(f'{type(e).__name__}: {e}')
            if not a.watch:
                break
            log(f'Next check in {a.interval} seconds. Press Ctrl+C to stop.')
            time.sleep(a.interval)
    except KeyboardInterrupt:
        log('Training engine stopped manually')


if __name__ == '__main__':
    main()
