"""Compare workload-visible routes with IAM and operator-supplied JSON inventories."""
import argparse
import http.client
import json
import os
import re
import ssl
import sqlite3
import sys
from pathlib import Path
from urllib.parse import urlsplit
from uuid import UUID

MODES = ('autonomous', 'on_behalf_of')
SCOPE = r'proxy:(llm|agent|api|mcp):[a-z][a-z0-9_-]{0,62}'


def unique(pairs):
    obj = {}
    for key, value in pairs:
        if key in obj:
            raise ValueError('duplicate key')
        obj[key] = value
    return obj


def decode(data):
    return json.loads(data, object_pairs_hook=unique)


def read(path):
    return decode(Path(path).read_bytes())


def request(origin, path, context, token=None, body=None):
    url = urlsplit(origin)
    if url.scheme != 'https' or not url.hostname or url.username is not None or url.path not in ('', '/') or url.query or url.fragment:
        raise ValueError('expected HTTPS origin')
    conn = http.client.HTTPSConnection(url.hostname, url.port, context=context, timeout=15)
    headers = {'Content-Type': 'application/json'}
    if token:
        headers['Authorization'] = 'Bearer ' + token
    try:
        conn.request('GET' if body is None else 'PUT', path,
                     None if body is None else json.dumps(body), headers)
        response = conn.getresponse()
        if response.status != 200:
            raise ValueError('HTTP ' + str(response.status))
        data = response.read(8388609)
        if len(data) > 8388608:
            raise ValueError('oversized response')
        return decode(data)
    finally:
        conn.close()


def sources(job):
    # Map external names explicitly. Never guess a privileged alias from a display name.
    for spec in job.get('openapi', []):
        doc = read(spec)
        if not doc['openapi'].startswith('3.'):
            raise ValueError('expected OpenAPI 3')
        for path, methods in doc['paths'].items():
            if '$ref' in methods:
                raise ValueError('resolve path references before import')
            for verb, op in methods.items():
                if verb in 'get put post delete patch head options trace'.split():
                    yield 'api', op.get('operationId') or verb.upper()+' '+path, None
    for spec in job.get('mcp', []):
        doc = read(spec)
        result = doc.get('result', doc)
        if result.get('nextCursor'):
            raise ValueError('merge paginated tools first')
        for tool in result['tools']:
            yield 'mcp', tool['name'], None
    if 'octop' in job:
        routes = read(job['octop']) if job['octop'] != '@env' else decode(os.environ['OPS_BUSINESS_ROUTES'])
        for alias, mode in routes.items():
            if mode not in MODES or alias in ('ticket', 'passages'):
                raise ValueError('invalid Octop route')
            yield 'octop', alias, mode


def compare(job, catalog, items):
    app, agent = str(UUID(job['app'])), str(UUID(job['agent']))
    if not isinstance(catalog, list) or not isinstance(items, list):
        raise ValueError('invalid inventory response')
    expected = {r['scope']: r for r in items if r['agent_id'] == agent and r['required']}
    live, external, unmapped = {}, {}, []
    for r in catalog:
        scope = r['scope']
        if (not re.fullmatch(SCOPE, scope) or scope != 'proxy:'+r['kind']+':'+r['alias']
                or scope in live or r['execution_mode'] not in MODES
                or not re.fullmatch('[0-9a-f]{64}', r['route_hash'])):
            raise ValueError('invalid gateway catalog')
        live[scope] = r
    seen = set()
    for kind, name, mode in sources(job):
        key = kind+':'+name
        if key in seen:
            raise ValueError('ambiguous source')
        seen.add(key)
        scope = job.get('map', {}).get(key)
        if not scope:
            unmapped.append(key)
            continue
        if not re.fullmatch(SCOPE, scope) or (kind != 'octop' and scope.split(':')[1] != kind):
            raise ValueError('wrong mapping')
        if kind == 'octop' and scope not in ('proxy:api:'+name, 'proxy:mcp:'+name):
            raise ValueError('wrong tool alias')
        external.setdefault(scope, {})[key] = mode
    if set(job.get('map', {})) - seen:
        raise ValueError('stale mapping')
    rows = []
    for scope in sorted(set(expected) | set(live) | set(external)):
        route, base = live.get(scope), expected.get(scope)
        refs = external.get(scope, {})
        issues = []
        if not route:
            issues.append('NOT_VISIBLE')
        if not base:
            issues.append('UNMANAGED')
        elif base['finding'] != 'VERIFIED':
            issues.append(base['finding'])
        if route:
            if base and route['route_hash'] != base['expected_hash']:
                issues.append('LIVE_HASH')
            if base and route['execution_mode'] != base['expected_mode']:
                issues.append('LIVE_MODE')
            if any(m and m != route['execution_mode'] for m in refs.values()):
                issues.append('OCTOP_MODE')
        rows.append(dict(scope=scope, sources=sorted(refs), issues=issues,
                         required=bool(base), verified=bool(base and base['finding']=='VERIFIED'),
                         execution_mode=route and route['execution_mode'], route_hash=route and route['route_hash']))
    return dict(app=app, agent=agent, rows=rows, unmapped=sorted(unmapped))


def plan(report, approved):
    candidates = {r['scope']: r for r in report['rows'] if r['issues'] == ['UNMANAGED']}
    for scope, approval in approved.items():
        if scope not in candidates:
            raise PlanError('route is no longer eligible for onboarding')
        row = candidates[scope]
        if (approval['execution_mode'] != row['execution_mode'] or approval['route_hash'] != row['route_hash']
                or not re.fullmatch('[a-zA-Z0-9_.:-]{1,128}', approval['reference'])):
            raise PlanError('approval drift')
        yield dict(agent_id=report['agent'], scope=scope, revision=0, bypass_risk=False,
                   execution_mode=row['execution_mode'], route_hash=row['route_hash'], reference=approval['reference'])


def index(snapshot):
    result = {}
    for report in snapshot['workloads']:
        findings = {r['scope']+' '+issue for r in report['rows'] for issue in r['issues']}
        findings.update('UNMAPPED '+key for key in report['unmapped'])
        result[report['app'], report['agent']] = findings
    return result


class PlanError(ValueError):
    """Only static, safe-to-display preflight messages."""


def parse_plan(document):
    if set(document) != {'version', 'entries'} or type(document['version']) is not int or document['version'] != 1:
        raise PlanError('unsupported inventory plan')
    if not isinstance(document['entries'], list) or not document['entries']:
        raise PlanError('empty inventory plan')
    groups = {}
    for entry in document['entries']:
        if set(entry) != {'app', 'agent', 'scope', 'reference', 'route_hash', 'execution_mode'}:
            raise PlanError('unexpected plan fields')
        pair = UUID(entry['app']), UUID(entry['agent'])
        entries = groups.setdefault(pair, {})
        scope = entry['scope']
        if scope in entries or not re.fullmatch(SCOPE, scope):
            raise PlanError('duplicate or invalid scope')
        entries[scope] = entry
    return groups


def run(config, apply=False, document=None):
    pending = parse_plan(document) if document is not None else {}
    if document is not None and any(job.get('approved') for job in config['jobs']):
        raise PlanError('cannot mix plan and inline approvals')
    token = Path(config['token_file']).read_text().strip()
    if not token or not config['jobs']:
        raise ValueError('missing credentials or jobs')
    iam = ssl.create_default_context(cafile=config.get('iam_ca'))
    reports, writes, seen = [], [], set()
    for job in config['jobs']:
        pair = UUID(job['app']), UUID(job['agent'])
        if pair in seen:
            raise ValueError('duplicate workload')
        seen.add(pair)
        path = '/api/v1/admin/applications/'+str(pair[0])+'/coverage'
        tls = ssl.create_default_context(cafile=job.get('ca'))
        tls.load_cert_chain(job['cert'], job['key'])
        catalog = request(job['gateway'], '/api/v1/security/proxy/routes', tls)
        coverage = request(config['iam'], path, iam, token)
        report = compare(job, catalog, coverage['items'])
        reports.append(report)
        if document is not None or apply:
            approvals = pending.pop(pair, {}) if document is not None else job.get('approved', {})
            writes.extend((path, body) for body in plan(report, approvals))
    if pending:
        raise PlanError('unknown workload in plan')
    rows = [r for report in reports for r in report['rows']]
    result = dict(workloads=reports, required=sum(r['required'] for r in rows),
                  verified=sum(r['verified'] for r in rows), aligned=sum(not r['issues'] for r in rows),
                  gaps=sum(bool(r['issues']) for r in rows)+sum(len(r['unmapped']) for r in reports))
    previous = read(config['previous']) if config.get('previous') else None
    if 'workflow_sources' in config:
        from workflow_inventory import discover, changes
        sources = config['workflow_sources']
        if not isinstance(sources,list) or not sources:
            raise ValueError('missing workflow sources')
        links = discover(sources,reports)
        result['workflow_links'] = links
        result['workflow_reviews'] = sum(bool(r['issues']) for r in links)
        if previous is not None and 'workflow_links' in previous:
            result['workflow_changes'] = changes(previous['workflow_links'],links)
    if previous is not None:
        before = index(previous)
        after = index(result)
        if before.keys() != after.keys():
            raise ValueError('workload set changed')
        result['changes'] = [
            dict(app=app, agent=agent, opened=sorted(after[pair]-before[pair]),
                 cleared=sorted(before[pair]-after[pair]))
            for pair in sorted(before) for app, agent in [pair]
        ]
    result['preflight_count'] = len(writes)
    if not apply:
        writes = []
    for path, body in writes:
        request(config['iam'], path, iam, token, body)
    result['created_after_snapshot'] = len(writes)
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('config')
    parser.add_argument('--apply', action='store_true')
    parser.add_argument('--plan', help='Console JSON plan. Recheck only unless --apply is specified.')
    args = parser.parse_args()
    try:
        document = read(args.plan) if args.plan is not None else None
        if args.plan is not None and not isinstance(document, dict):
            raise PlanError('invalid console plan')
        output = run(read(args.config), args.apply, document)
    except PlanError as exc:
        sys.exit('Plan rejected before writing: '+str(exc))
    except (sqlite3.Error, OSError, ValueError, KeyError, AttributeError, TypeError, http.client.HTTPException) as exc:
        sys.exit('Inventory failed ('+type(exc).__name__+'). Recheck inputs and IAM before retrying.')
    print(json.dumps(output, ensure_ascii=False, indent=2))
    sys.exit(2 if output['gaps'] or output.get('workflow_reviews') else 0)
