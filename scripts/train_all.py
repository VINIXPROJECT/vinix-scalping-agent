"""One bounded training cycle, launched by Spring Boot. Never promotes models."""
import argparse
import hashlib
import json
from pathlib import Path
from datetime import datetime, timezone
import train_local as local
import train_orderflow as flow
import train_commodity as commodity

STRATEGIES = ('paired', 'ORDER_BLOCK_RETEST', 'CVD_DIVERGENCE', 'FLOW_MOMENTUM', 'VWAP_FLOW_RECLAIM', 'POC_BREAKOUT', 'LIQUIDITY_SWEEP', 'FLOW_REVERSAL', 'FLOW_ABSORPTION', 'THREE_OF_FIVE', 'THREE_OF_FIVE_5M', 'ROLLING_FOUR_OF_FIVE', 'FOUR_OF_FIVE_15S', 'FOUR_OF_FIVE_30S', 'FOUR_OF_FIVE_45S', 'FOUR_OF_FIVE_DEPTH')

def cycle(root):
    root.mkdir(parents=True, exist_ok=True)
    status = root / 'automation.json'
    try:
        previous = json.loads(status.read_text(encoding='utf-8')).get('jobs', {})
    except (OSError, ValueError):
        previous = {}
    jobs = {}
    def save():
        local.write(status, {'updated': datetime.now(timezone.utc).isoformat(), 'jobs': jobs})
    def job(name, source, out, minimum, days_needed, schema=None, strategy=None, trainer=None):
        old = previous.get(name, {})
        entry = {'state': 'CHECKING', 'needed': minimum, 'daysNeeded': days_needed, 'lastSuccess': old.get('lastSuccess'), 'fingerprint': old.get('fingerprint')}
        jobs[name] = entry
        try:
            raw, rows, days = local.read_dataset(source)
            if strategy:
                rows = [r for r in rows if r['strategy'] == 'Lab: Flow research ' + strategy]
                days = sorted({r['day'] for r in rows})
            entry.update(trades=len(rows), days=len(days))
            fingerprint = hashlib.sha256(json.dumps(rows, sort_keys=True).encode()).hexdigest()
            if len(rows) < minimum or len(days) < days_needed:
                entry['state'] = 'COLLECTING'
            elif fingerprint == old.get('fingerprint') and (out/'candidate.json').exists() and (out/'validation.json').exists():
                entry['state'] = 'UNCHANGED'
            else:
                entry['state'] = 'TRAINING'; save()
                out.mkdir(parents=True, exist_ok=True)
                if trainer:
                    result = trainer()
                elif strategy:
                    result = flow.train(source, 'Lab: Flow research ' + strategy)
                else:
                    result = local.train(out, (raw, rows, days), schema)
                if not isinstance(result, dict) or not (out/'candidate.json').is_file() or not (out/'validation.json').is_file():
                    entry.update(state='NO_CANDIDATE', note='Trainer did not publish a candidate')
                else:
                    entry.update(state='CANDIDATE_READY' if result.get('passesScreen') else 'VALIDATION_FAILED', fingerprint=fingerprint, lastSuccess=datetime.now(timezone.utc).isoformat())
            if (out/'validation.json').exists():
                report = json.loads((out/'validation.json').read_text(encoding='utf-8'))
                entry['passesScreen'] = report.get('passesScreen', False)
        except FileNotFoundError as e:
            entry.update(state='COLLECTING', note=str(e))
        except Exception as e:
            entry.update(state='ERROR', note=f'{type(e).__name__}: {e}')
        save()
    job('scalper-v1', root, root, 200, 20, 'scalp-features-v1')
    job('scalper-v2', root, root/'v2', 800, 20, 'scalp-features-v2')
    for name in ('vwap', 'ema', 'cross'):
        job(name, root/name, root/name, 200, 20, local.LAB)
    for name in STRATEGIES:
        job(name, root/'orderflow', root/'orderflow'/name, 500, 30, strategy=name)
    base = root/'commodity'
    if (base/'settings.json').is_file():   # written by the app; commodity trades are never mixed with index options
        try:
            minimum, days_needed, _ = commodity.settings(base)
        except (OSError, ValueError, KeyError) as e:
            jobs['commodity'] = {'state': 'ERROR', 'note': f'{type(e).__name__}: {e}'}; save()
            return
        for f in sorted(p for p in base.iterdir() if (p/'trades.json').is_file()):
            job('commodity/' + f.name, f, f, minimum, days_needed, trainer=lambda f=f: commodity.train(base, f, f.name))

if __name__ == '__main__':
    p = argparse.ArgumentParser(); p.add_argument('--dir', type=Path, required=True)
    cycle(p.parse_args().dir.resolve())
