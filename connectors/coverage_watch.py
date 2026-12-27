"""Read-only discovery. Emit one JSON event per sweep, without tokens or endpoints."""
import argparse
import json
import ssl
import time
from pathlib import Path

import asset_sync


def evaluate(report, inventory):
    routes = {r['scope']: r for r in inventory['routes'] if r['agent_id'] == report['agent']}
    visible = {r['scope']: r for r in report['rows']}
    gaps = []
    for scope in sorted(routes.keys() | visible.keys()):
        configured, live = routes.get(scope), visible.get(scope)
        issues = set(live['issues'] if live else ['NOT_VISIBLE'])
        if not configured:
            issues.add('NO_IAM_ROUTE')
        else:
            if not configured['declared']:
                issues.add('UNDECLARED')
            if not configured['policy_enabled']:
                issues.add('POLICY_OFF')
            if configured['finding'] != 'VERIFIED':
                issues.add(configured['finding'])
            if not configured['covered']:
                issues.add('FLEET_' + configured['fleet'])
            if live and configured['expected_hash'] != live['route_hash']:
                issues.add('LIVE_HASH')
            if live and configured['expected_mode'] != live['execution_mode']:
                issues.add('LIVE_MODE')
        if issues:
            gaps.append(dict(scope=scope, issues=sorted(issues)))
    total = len(routes.keys() | visible.keys())
    member = next((m for m in inventory['members'] if m['agent_id'] == report['agent']), None)
    return dict(review=('CONFLICT' if member.get('blocked') else member['state']) if member else 'NO_BINDING', app=report['app'], agent=report['agent'], discovered=total,
                verified=total-len(gaps), gaps=gaps, unmapped=len(report['unmapped']))


def sweep(config):
    snapshot = asset_sync.run(config)  # never pass a plan or enable writes
    iam = ssl.create_default_context(cafile=config.get('iam_ca'))
    token = Path(config['token_file']).read_text().strip()
    inventories, reports = {}, []
    for report in snapshot['workloads']:
        app = report['app']
        if app not in inventories:
            inventories[app] = asset_sync.request(config['iam'], '/api/v1/admin/certification/'+app, iam, token)
        reports.append(evaluate(report, inventories[app]))
    reviews = snapshot.get('workflow_reviews', 0)
    unassigned = [dict(app=app, scope=row['scope']) for app, data in inventories.items()
                  for row in data['routes'] if row['agent_id'] is None]
    needs_review = sum(r['review'] in ('NEW', 'CHANGED', 'DUE', 'CONFLICT') for r in reports)
    incomplete = reviews or unassigned or any(r['review'] == 'NO_BINDING' or r['gaps'] or r['unmapped'] or not r['discovered'] for r in reports)
    return dict(status='GAPS' if incomplete else 'VERIFIED', workloads=reports, workflow_reviews=reviews,
                unassigned=unassigned, needs_review=needs_review)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('config')
    parser.add_argument('--interval', type=int, default=0, help='Seconds between sweeps, minimum 30. Default once.')
    args = parser.parse_args()
    if args.interval and args.interval < 30:
        parser.error('interval must be at least 30')
    while True:
        started = int(time.time())
        try:
            result = sweep(asset_sync.read(args.config))
        except Exception as exc:
            result = dict(status='UNKNOWN', error=type(exc).__name__)
        print(json.dumps(dict(result, started=started, finished=int(time.time()))), flush=True)
        if not args.interval:
            raise SystemExit({'VERIFIED': 0, 'UNKNOWN': 1, 'GAPS': 2}[result['status']])
        time.sleep(args.interval)
