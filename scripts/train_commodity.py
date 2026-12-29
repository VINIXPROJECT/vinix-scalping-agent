"""Commodity candidates: own folder, own facts, one model per strategy. Called by train_all.py, which the app starts by itself. Never approves a model.

Data: <model folder>/commodity/<strategy>/trades.json, written by the app from its own checked paper trades (CommodityMl.java).
Days are kept in order: train on the first 60%, correct the chances on the next 20%, test on the last 20%, and a walk-forward test on top (train_local.py).
"""
import json
from datetime import datetime
from pathlib import Path

import train_local as local

SCHEMA = 'commodity-features-v1'


def settings(root):
    """Limits and the list of facts, as the running app wrote them."""
    s = json.loads((root / 'settings.json').read_text(encoding='utf-8'))
    if s.get('schema') != SCHEMA:
        raise ValueError(f"The app uses facts {s.get('schema')}, this script {SCHEMA}")
    return int(s['minTrades']), int(s['minDays']), list(s['features'])


def check(rows, name, features):
    """Every row must belong to this strategy and to this list of facts, and must have ended after it began."""
    for r in rows:
        if r.get('schema') != SCHEMA or r.get('strategy') != name or len(r['x']) != len(features):
            raise ValueError(f"Trade {r.get('id')} does not belong to {name} with {SCHEMA}")
        if datetime.fromisoformat(r['closed'].replace('Z', '+00:00')) < datetime.fromisoformat(r['created'].replace('Z', '+00:00')):
            raise ValueError(f"Trade {r['id']} ended before it began")
    if len({r['version'] for r in rows}) > 1:
        raise ValueError('Trades of different rule versions are never mixed')


def train(root, out, name):
    minimum, days_needed, features = settings(root)
    raw, rows, days = local.read_dataset(out)
    check(rows, name, features)
    if len(rows) < minimum or len(days) < days_needed:
        raise ValueError(f'Needs {minimum} checked trades on {days_needed} days')
    report = local.train(out, (raw, rows, days), SCHEMA)
    file = out / 'candidate.json'
    model = json.loads(file.read_text(encoding='utf-8'))
    model['validation'].update(strategy=name, features=features, test=report['test'], walkForward=report['walkForward']['chosen'], checks=report['checks'])
    local.write(file, model)
    return report
