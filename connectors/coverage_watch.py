"""Read-only discovery. Emit one JSON event per sweep, without tokens or endpoints."""
import argparse
from datetime import datetime, timezone
import re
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


def release_findings(report, inventory, approved):
    """Check a separately approved exact scope set, including removed jobs."""
    agent = report['agent']
    members = [m for m in inventory['members'] if m['agent_id'] == agent]
    if len(members) > 1:
        raise ValueError('ambiguous binding')
    member = members[0] if members else {}
    issues = []
    if member.get('enabled') is not True:
        issues.append('INACTIVE_BINDING')
    if member.get('state') != 'CURRENT':
        issues.append('REVIEW_REQUIRED')
    if member.get('blocked'):
        issues.append('CONFLICT')
    if member.get('eligibility') not in ('MATCH', 'UNRESTRICTED'):
        issues.append('INELIGIBLE')
    if member.get('valid_until') is not None:
        expires = datetime.fromisoformat(member['valid_until'])
        if expires <= datetime.now(timezone.utc):
            issues.append('EXPIRED')
    if any(job['agent_id'] == agent for job in inventory['sync']):
        issues.append('REVOCATION_PENDING')
    routes = {r['scope']: r for r in inventory['routes'] if r['agent_id'] == agent}
    live = {r['scope']: r for r in report['rows']}
    findings = []
    for scope in sorted(approved.keys() | routes.keys() | live.keys()):
        entry = approved.get(scope)
        row = live.get(scope)
        errors = []
        if not entry:
            errors.append('OUTSIDE_APPROVAL')
        else:
            if not row:
                errors.append('MISSING_SCOPE')
            else:
                if entry['execution_mode'] != row['execution_mode']:
                    errors.append('APPROVED_MODE_DRIFT')
                if entry['route_hash'] != row['route_hash']:
                    errors.append('APPROVED_HASH_DRIFT')
            if entry['execution_mode'] == 'on_behalf_of' and member.get('linked') is not True:
                errors.append('USER_NOT_LINKED')
        if scope not in (member.get('scopes') or '').split():
            errors.append('OUTSIDE_BINDING')
        if member.get('role_name') is not None and scope not in (member.get('role_scopes') or '').split():
            errors.append('OUTSIDE_ROLE')
        if routes.get(scope, {}).get('required') is not True:
            errors.append('NOT_REQUIRED')
        if errors:
            findings.append(dict(scope=scope, issues=errors))
    return dict(identity=issues, scopes=findings)


def approved_routes(document):
    groups = asset_sync.parse_plan(document)
    for entries in groups.values():
        for entry in entries.values():
            if (entry['execution_mode'] not in asset_sync.MODES or
                    not re.fullmatch('[0-9a-f]{64}', entry['route_hash']) or
                    not re.fullmatch('[a-zA-Z0-9_.:-]{1,128}', entry['reference'])):
                raise ValueError('invalid approval')
    return {(str(app), str(agent)): entries for (app, agent), entries in groups.items()}


def sweep(config, required=None):
    pending = approved_routes(required) if required is not None else {}
    blockers = []
    snapshot = asset_sync.run(config)  # never pass a plan or enable writes
    iam = ssl.create_default_context(cafile=config.get('iam_ca'))
    token = Path(config['token_file']).read_text().strip()
    inventories, reports = {}, []
    for report in snapshot['workloads']:
        app = report['app']
        if app not in inventories:
            inventories[app] = asset_sync.request(config['iam'], '/api/v1/admin/certification/'+app, iam, token)
        reports.append(evaluate(report, inventories[app]))
        if required is not None:
            pair = app, report['agent']
            findings = release_findings(report, inventories[app], pending.pop(pair, {}))
            if findings['identity'] or findings['scopes']:
                blockers.append(dict(app=app, agent=pair[1], **findings))
    for app, agent in sorted(pending):
        blockers.append(dict(app=app, agent=agent, identity=['MISSING_WORKLOAD'],
                             scopes=[dict(scope=k, issues=['MISSING_SCOPE']) for k in sorted(pending[app,agent])]))
    reviews = snapshot.get('workflow_reviews', 0)
    unassigned = [dict(app=app, scope=row['scope']) for app, data in inventories.items()
                  for row in data['routes'] if row['agent_id'] is None]
    needs_review = sum(r['review'] in ('NEW', 'CHANGED', 'DUE', 'CONFLICT') for r in reports)
    incomplete = not reports or blockers or reviews or unassigned or any(r['review'] == 'NO_BINDING' or r['gaps'] or r['unmapped'] or not r['discovered'] for r in reports)
    return dict(status='GAPS' if incomplete else 'VERIFIED', workloads=reports, workflow_reviews=reviews,
                unassigned=unassigned, needs_review=needs_review, release_blockers=blockers,
                approval_checked=required is not None)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('config')
    parser.add_argument('--interval', type=int, default=0, help='Seconds between sweeps, minimum 30. Default once.')
    parser.add_argument('--required', help='Independent approved scope plan, version 1')
    args = parser.parse_args()
    if args.interval and args.interval < 30:
        parser.error('interval must be at least 30')
    while True:
        started = int(time.time())
        try:
            plan = asset_sync.read(args.required) if args.required is not None else None
            if args.required is not None and not isinstance(plan, dict):
                raise ValueError('invalid release plan')
            result = sweep(asset_sync.read(args.config), plan)
        except Exception as exc:
            result = dict(status='UNKNOWN', error=type(exc).__name__)
        print(json.dumps(dict(result, started=started, finished=int(time.time()))), flush=True)
        if not args.interval:
            raise SystemExit({'VERIFIED': 0, 'UNKNOWN': 1, 'GAPS': 2}[result['status']])
        time.sleep(args.interval)
