"""Run one source under a systemd timer. Log counts only, never identities."""
import json
import os
import re
import sys
from pathlib import Path
from urllib.error import HTTPError

from directory_sync import machine_token, read_ldap, reconcile, scim, sync_groups


def run(source, cfg, secret):
    if not re.fullmatch('[a-z][a-z0-9_-]{0,31}', source) or source != cfg['source']:
        raise ValueError('instance mismatch')
    apply = cfg.get('scheduled_apply', False)
    limit = cfg.get('scheduled_limit', 20)
    if type(apply) is not bool or type(limit) is not int or limit < 1:
        raise ValueError('bad schedule')
    auth = machine_token(cfg, secret)
    runs = scim(cfg['iam'], auth, cfg.get('iam_ca'), 'Runs')
    run_id = runs('POST', '', {'applying': apply})['id']
    result = dict(status='FAILED', stage='USERS', changes=0, conflicts=0, writes=0)
    try:
        return execute(cfg, auth, apply, limit, result)
    finally:
        runs('POST', '/' + str(run_id), result)


def execute(cfg, auth, apply, limit, result):
    source = cfg['source']
    users = scim(cfg['iam'], auth, cfg.get('iam_ca'))
    report = reconcile(read_ldap(cfg), users, apply, limit)
    print(json.dumps(dict(stage='users', source=source, apply=apply,
                          counts=report['counts'], writes=report['writes'])), flush=True)
    result.update(changes=len(report['changes']), conflicts=report['counts'].get('conflict', 0),
                  writes=report['writes'])
    if result['conflicts']:
        result['status'] = 'CONFLICT'
        return 2
    if cfg.get('groups'):
        if not apply and report['changes']:
            result['status'] = 'DEFERRED'
            print('Group preview deferred until personnel changes are applied')
            return 0
        result['stage'] = 'GROUPS'
        groups = scim(cfg['iam'], auth, cfg.get('iam_ca'), 'Groups')
        report = sync_groups(read_ldap(cfg, True), users, groups, apply, limit)
        result['changes'] += len(report['changes'])
        result['writes'] += report['writes']
        print(json.dumps(dict(stage='groups', source=source, apply=apply,
                              cost=report['cost'], writes=report['writes'])), flush=True)
    result['status'] = 'SUCCESS'
    return 0


if __name__ == '__main__':
    try:
        directory = Path(os.environ['CREDENTIALS_DIRECTORY'])
        os.environ['LDAP_BIND_PASSWORD'] = (directory / 'bind').read_text().rstrip('\r\n')
        secret = (directory / 'sync').read_text().rstrip('\r\n')
        settings = json.loads(Path(sys.argv[2]).read_text())
        sys.exit(run(sys.argv[1], settings, secret))
    except HTTPError as exc:
        sys.exit(f'Sync stopped, HTTP {exc.code}. Check committed changes.')
    except Exception as exc:
        sys.exit(f'Sync stopped ({type(exc).__name__}). Check source, budget and pending jobs.')
