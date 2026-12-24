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


def snapshot(conn, cfg, by_dn=None):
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
            person = normalize(cfg, row['raw_attributes'])
            if by_dn is not None:
                if row['dn'] in by_dn:
                    raise ValueError('duplicate DN')
                by_dn[row['dn']] = person
            people.append(person)
        cookie = conn.result['controls'][PAGED]['value']['cookie']
        if cookie == b'':
            if len({p['externalId'] for p in people}) != len(people):
                raise ValueError('duplicate identity')
            return people
        if not isinstance(cookie, bytes) or cookie in seen:
            raise ValueError('invalid LDAP cursor')
        seen.add(cookie)


GROUP = 'urn:ietf:params:scim:schemas:core:2.0:Group'


class GroupError(ValueError):
    """Only constant diagnostic messages safe for operator output."""


def group_snapshot(conn, cfg):
    """Only direct members of explicitly pinned groups, from the same personnel scope."""
    people = {}
    snapshot(conn, cfg, people)
    if not people or not cfg['groups']:
        raise GroupError('empty scope')
    ad = cfg['kind'] == 'ad'
    attr = 'objectGUID' if ad else 'entryUUID'
    result = {}
    for spec in cfg['groups']:
        dn = checked(spec['dn'])
        conn.search(dn, '(objectClass=group)' if ad else '(objectClass=groupOfNames)',
                    search_scope='BASE', attributes=[attr, 'cn', 'member'], time_limit=30)
        if conn.result['result'] or len(conn.response) != 1 or conn.response[0]['type'] != 'searchResEntry':
            raise GroupError('unavailable group')
        raw = {k.lower(): v for k, v in conn.response[0]['raw_attributes'].items()}
        if any(k.startswith('member;') for k in raw) or len(raw[attr.lower()]) != 1 or len(raw['cn']) != 1:
            raise GroupError('incomplete group')
        key = raw[attr.lower()][0]
        gid = uuid.UUID(bytes_le=key) if ad else uuid.UUID(key.decode('ascii'))
        external = cfg['source'] + ':group:' + str(gid)
        if not gid.int or gid != uuid.UUID(spec['uuid']) or external in result:
            raise GroupError('group identity mismatch')
        refs = raw['member']
        if not refs or len(refs) > 1000 or len(set(refs)) != len(refs):
            raise GroupError('empty, duplicate or oversized group')
        if any(ref.decode() not in people for ref in refs):
            raise GroupError('group contains unresolved DN')
        members = [people[ref.decode()] for ref in refs]
        result[external] = {'name': checked(raw['cn'][0].decode()), 'members': members}
    return result


def sync_groups(groups, users, send, apply=False, limit=20, allow_clear=False):
    def lookup(api, key, detailed=False):
        params = {'filter': f'externalId eq "{key}"'}
        if detailed:
            params['includeVersions'] = 'true'
        data = api('GET', '?' + parse.urlencode(params))
        rows = data['Resources']
        if len(rows) != data['totalResults'] or len(rows) > 1 or (rows and rows[0]['externalId'] != key):
            raise GroupError('invalid SCIM response')
        return rows[0] if rows else None

    changes, writes, cached = [], [], {}
    cost = 0
    for key, group in groups.items():
        old = lookup(send, key, True)
        previous = {}
        if old:
            if old['displayName'] != group['name']:
                raise GroupError('group rename requires review')
            for entry in old['members']:
                if not entry['externalId'].startswith(key.split(':')[0] + ':'):
                    raise GroupError('mixed source membership')
                previous[entry['value']] = entry['current']
        desired = {}
        for person in group['members']:
            external = person['externalId']
            if external not in cached:
                cached[external] = lookup(users, external)
            local = cached[external]
            if not local or local['active'] != person['active'] or local['userName'] != person['userName']:
                raise GroupError('sync personnel first')
            if not local['active']:
                continue
            if local[EXT]['department'] != person.get(EXT, {}).get('department', ''):
                raise GroupError('unresolved department')
            uid = str(uuid.UUID(local['id']))
            if uid in desired or previous.get(uid) is False:
                raise GroupError('duplicate or stale membership requires review')
            desired[uid] = {'value': uid, 'version': local['meta']['version']}
        added = sorted(desired.keys() - previous.keys())
        removed = sorted(previous.keys() - desired.keys())
        if old and not added and not removed:
            continue
        if previous and not desired and apply and not allow_clear:
            raise GroupError('clearing a group requires explicit approval')
        cost += max(1, len(added) + len(removed))
        changes.append({'externalId': key, 'action': 'replace' if old else 'create',
                        'added': added, 'removed': removed})
        members = [desired[k] for k in sorted(desired)]
        if old:
            writes.append(('PATCH', '/' + str(uuid.UUID(old['id'])), {'schemas': [PATCH],
                'Operations': [{'op': 'replace', 'path': 'members', 'value': members}]}, old['meta']['version']))
        else:
            writes.append(('POST', '', {'schemas': [GROUP], 'externalId': key,
                                        'displayName': group['name'], 'members': members}))
    if apply:
        if cost > limit:
            raise OverflowError('member change limit exceeded')
        for args in writes:
            send(*args)
    return {'changes': changes, 'cost': cost, 'writes': len(writes) if apply else 0}


def read_ldap(cfg, groups=False):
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
                          auto_referrals=False, auto_range=False, raise_exceptions=True, receive_timeout=35) as conn:
        if not conn.bound:
            raise ValueError('bind failed')
        return group_snapshot(conn, cfg) if groups else snapshot(conn, cfg)


class NoRedirect(request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def machine_token(config, secret):
    import time
    url = config['token_url']
    parsed = parse.urlsplit(url)
    if (parsed.scheme != 'https' or not parsed.hostname or parsed.username is not None or
            parsed.query or parsed.fragment or not secret or not re.fullmatch('[a-z][a-z0-9_-]{0,31}', config['source'])):
        raise ValueError('invalid token endpoint')
    opener = request.build_opener(NoRedirect(), request.HTTPSHandler(
        context=ssl.create_default_context(cafile=config.get('token_ca'))))
    return credentials(opener, url, config['source'], secret, time.monotonic)


def credentials(opener, url, source, secret, clock):
    token, expires = None, 0
    def issue():
        nonlocal token, expires
        now = clock()
        if now >= expires:
            body = parse.urlencode({'grant_type': 'client_credentials',
                                    'client_id': 'agentiam-sync-' + source, 'client_secret': secret})
            with opener.open(request.Request(url, data=body.encode()), timeout=15) as response:
                result = json.load(response)
            if result['token_type'].lower() != 'bearer' or not result['access_token']:
                raise ValueError('invalid service token')
            token = result['access_token']
            expires = now + max(0, int(result['expires_in']) - 30)
        return token
    return issue


def scim(origin, token, ca=None, resource='Users'):
    url = parse.urlsplit(origin)
    if (url.scheme != 'https' or not url.hostname or url.username is not None or
            url.path not in ('', '/') or url.query or url.fragment or not token):
        raise ValueError('expected IAM HTTPS origin and token')
    opener = request.build_opener(NoRedirect(), request.HTTPSHandler(context=ssl.create_default_context(cafile=ca)))
    return transport(opener, origin.rstrip('/'), token, resource)


def transport(opener, origin, token, resource='Users'):
    if resource not in ('Users', 'Groups', 'Runs'):
        raise ValueError('invalid resource')
    def send(method, path='', data=None, version=None):
        prefix = '/api/v1/sync/' if callable(token) else '/api/v1/admin/'
        headers = {'Authorization': 'Bearer ' + (token() if callable(token) else token), 'Content-Type': 'application/scim+json'}
        if version:
            headers['If-Match'] = version
        req = request.Request(origin + prefix + 'scim/v2/' + resource + path,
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
    parser.add_argument('--groups', action='store_true', help='sync only pinned groups after personnel reconciliation')
    parser.add_argument('--allow-clear', action='store_true', help='allow removal of all members when all are inactive')
    args = parser.parse_args()
    try:
        with open(args.config, encoding='utf-8') as f:
            config = json.load(f)
        auth = (machine_token(config, os.environ['IAM_SYNC_SECRET']) if 'token_url' in config
                else os.environ['IAM_ADMIN_TOKEN'])
        client = scim(config['iam'], auth, config.get('iam_ca'))
        if args.groups:
            api = scim(config['iam'], auth, config.get('iam_ca'), 'Groups')
            result = sync_groups(read_ldap(config, True), client, api, args.apply, args.limit, args.allow_clear)
        else:
            result = reconcile(read_ldap(config), client, args.apply, args.limit)
        print(json.dumps(result))
        sys.exit(2 if result.get('counts', {}).get('conflict') else 0)
    except GroupError as exc:
        sys.exit(f'Group preflight stopped: {exc}')
    except OverflowError:
        sys.exit('Write limit exceeded. No changes applied. Review the preview.')
    except error.HTTPError as exc:
        sys.exit(f'SCIM HTTP {exc.code}. Check applied changes and preview again.')
    except Exception as exc:
        sys.exit(f'Sync stopped ({type(exc).__name__}). Check source, write limit and pending disables. Preview again.')
