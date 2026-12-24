"""One-shot LDAPS to Agent IAM SCIM reconciliation. Preview unless --apply."""
import argparse
import collections
import json
import os
import re
import ssl
import sys
import uuid
from urllib import request, error, parse

CORE = 'urn:ietf:params:scim:schemas:core:2.0:User'
EXT = 'urn:ietf:params:scim:schemas:extension:enterprise:2.0:User'
PATCH = 'urn:ietf:params:scim:api:messages:2.0:PatchOp'
PAGED = '1.2.840.113556.1.4.319'


def checked(value):
    if not isinstance(value, str) or not 1 <= len(value) <= 128 or value.strip() != value or not value.isprintable():
        raise ValueError('invalid directory value')
    return value


def profile(cfg):
    if cfg['kind'] == 'ad':
        return ('(&(objectCategory=person)(objectClass=user))',
                ['objectGUID', 'sAMAccountName', 'department', 'userAccountControl'])
    if cfg['kind'] == 'ldap' and re.fullmatch('[A-Za-z][A-Za-z0-9-]*', cfg['active_attribute']):
        return ('(objectClass=inetOrgPerson)', ['entryUUID', 'uid', 'ou', cfg['active_attribute']])
    raise ValueError('unsupported source')


def normalize(cfg, raw):
    source = cfg['source']
    if not re.fullmatch('[a-z][a-z0-9_-]{0,31}', source):
        raise ValueError('invalid source')
    values = {k.lower(): v for k, v in raw.items()}
    fields = profile(cfg)[1]
    def one(field):
        items = values[field.lower()]
        if len(items) != 1 or not items[0]:
            raise ValueError('required single-valued attribute')
        return items[0]
    key, login, state = map(one, (fields[0], fields[1], fields[3]))
    if cfg['kind'] == 'ad':
        identity = uuid.UUID(bytes_le=key)
        if not state.isdigit():
            raise ValueError('invalid userAccountControl')
        active = not (int(state) & 2)
    else:
        identity = uuid.UUID(key.decode('ascii'))
        active = {b'TRUE': True, b'FALSE': False}[state.upper()]
    if not identity.int:
        raise ValueError('empty UUID')
    person = {'schemas': [CORE], 'externalId': source + ':' + str(identity),
              'userName': checked(login.decode()), 'active': active}
    if values.get(fields[2].lower()):
        person[EXT] = {'department': checked(one(fields[2]).decode())}
        person['schemas'].append(EXT)
    return person


def snapshot(conn, cfg):
    query, attrs = profile(cfg)
    cookie, seen, people = None, set(), []
    while True:
        conn.search(checked(cfg['base_dn']), query, attributes=attrs,
                    paged_size=250, paged_criticality=True, paged_cookie=cookie, time_limit=30)
        if conn.result['result'] != 0:
            raise ValueError('LDAP search failed')
        for row in conn.response:
            if row['type'] != 'searchResEntry':
                raise ValueError('incomplete LDAP search')
            people.append(normalize(cfg, row['raw_attributes']))
        cookie = conn.result['controls'][PAGED]['value']['cookie']
        if cookie == b'':
            return people
        if not isinstance(cookie, bytes) or cookie in seen:
            raise ValueError('invalid LDAP cursor')
        seen.add(cookie)


def read_ldap(cfg):
    import ldap3
    host = cfg['host']
    if not re.fullmatch(r'[A-Za-z0-9.-]+', host):
        raise ValueError('invalid LDAPS host')
    tls = ldap3.Tls(validate=ssl.CERT_REQUIRED, ca_certs_file=cfg.get('ldap_ca'))
    server = ldap3.Server(host, port=636, use_ssl=True, tls=tls, connect_timeout=10, get_info=ldap3.NONE)
    password = os.environ['LDAP_BIND_PASSWORD']
    if not password:
        raise ValueError('missing password')
    with ldap3.Connection(server, user=checked(cfg['bind_dn']), password=password, read_only=True,
                          auto_referrals=False, raise_exceptions=True, receive_timeout=35) as conn:
        if not conn.bound:
            raise ValueError('bind failed')
        return snapshot(conn, cfg)


class NoRedirect(request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def scim(origin, token, ca=None):
    url = parse.urlsplit(origin)
    if (url.scheme != 'https' or not url.hostname or url.username is not None or
            url.path not in ('', '/') or url.query or url.fragment or not token):
        raise ValueError('expected IAM HTTPS origin and token')
    opener = request.build_opener(NoRedirect(), request.HTTPSHandler(context=ssl.create_default_context(cafile=ca)))
    return transport(opener, origin.rstrip('/'), token)


def transport(opener, origin, token):
    def send(method, path='', data=None, version=None):
        headers = {'Authorization': 'Bearer ' + token, 'Content-Type': 'application/scim+json'}
        if version:
            headers['If-Match'] = version
        req = request.Request(origin + '/api/v1/admin/scim/v2/Users' + path,
                              None if data is None else json.dumps(data).encode(), headers, method=method)
        with opener.open(req, timeout=30) as response:
            if response.headers.get('X-Keycloak-Sync') == 'FAILED':
                raise RuntimeError('client disable pending')
            return json.load(response)
    return send


def reconcile(people, send, apply=False, limit=20):
    if not people:
        raise ValueError('empty snapshot')
    ids = {p['externalId'] for p in people}
    names = {p['userName'].casefold() for p in people}
    if len(ids) != len(people) or len(names) != len(people):
        raise ValueError('duplicate source records')
    def find(field, value):
        if '"' in value:
            raise ValueError('unsupported SCIM filter')
        result = send('GET', '?' + parse.urlencode({'filter': f'{field} eq "{value}"'}))
        rows = result['Resources']
        if len(rows) != result['totalResults'] or len(rows) > 1:
            raise ValueError('ambiguous lookup')
        return rows[0] if rows else None

    plan = []
    for person in people:
        old = find('externalId', person['externalId'])
        if not old:
            action = 'conflict' if find('userName', person['userName']) else 'create'
        elif old['externalId'] != person['externalId']:
            raise ValueError('identity mismatch')
        elif old['active'] and not person['active']:
            action = 'disable'
        elif old['userName'] != person['userName'] or old['active'] != person['active']:
            action = 'conflict'
        elif person['active'] and EXT not in person and old[EXT]['department']:
            action = 'conflict'
        elif person['active'] and EXT in person and old[EXT]['department'] != person[EXT]['department']:
            action = 'transfer'
        else:
            action = 'unchanged'
        plan.append((action, person, old))
    counts = collections.Counter(a for a, _, _ in plan)
    report = {'counts': dict(counts), 'writes': 0, 'changes': [
        {'action': a, 'externalId': p['externalId']} for a, p, _ in plan if a != 'unchanged']}
    if not apply:
        return report
    if sum(counts[a] for a in ('disable', 'transfer', 'create')) > limit:
        raise OverflowError('write limit exceeded')
    for action, person, old in sorted(plan, key=lambda row: row[0] != 'disable'):
        if action == 'create':
            send('POST', '', person)
        elif action in ('disable', 'transfer'):
            path, value = ('active', False) if action == 'disable' else (EXT + ':department', person[EXT]['department'])
            send('PATCH', '/' + str(uuid.UUID(old['id'])), {'schemas': [PATCH], 'Operations': [
                {'op': 'replace', 'path': path, 'value': value}]}, old['meta']['version'])
        else:
            continue
        report['writes'] += 1
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('config')
    parser.add_argument('--apply', action='store_true')
    parser.add_argument('--limit', type=int, default=20)
    args = parser.parse_args()
    try:
        with open(args.config, encoding='utf-8') as f:
            config = json.load(f)
        client = scim(config['iam'], os.environ['IAM_ADMIN_TOKEN'], config.get('iam_ca'))
        result = reconcile(read_ldap(config), client, args.apply, args.limit)
        print(json.dumps(result))
        sys.exit(2 if result['counts'].get('conflict') else 0)
    except OverflowError:
        sys.exit('Write limit exceeded. No changes applied. Review the preview.')
    except error.HTTPError as exc:
        sys.exit(f'SCIM HTTP {exc.code}. Check applied changes and preview again.')
    except Exception as exc:
        sys.exit(f'Sync stopped ({type(exc).__name__}). Check source, write limit and pending disables. Preview again.')
