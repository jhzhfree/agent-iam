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
    users = scim(cfg['iam'], auth, cfg.get('iam_ca'))
    report = reconcile(read_ldap(cfg), users, apply, limit)
    print(json.dumps(dict(stage='users', source=source, apply=apply,
                          counts=report['counts'], writes=report['writes'])), flush=True)
    if report['counts'].get('conflict'):
        return 2
    if cfg.get('groups'):
        if not apply and report['changes']:
            print('Group preview deferred until personnel changes are applied')
            return 0
        groups = scim(cfg['iam'], auth, cfg.get('iam_ca'), 'Groups')
        report = sync_groups(read_ldap(cfg, True), users, groups, apply, limit)
        print(json.dumps(dict(stage='groups', source=source, apply=apply,
                              cost=report['cost'], writes=report['writes'])), flush=True)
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
