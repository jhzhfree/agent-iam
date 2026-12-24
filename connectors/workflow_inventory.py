"""Read only Octop scheduling metadata. Never infer a grant from a relationship."""
import hashlib
import json
import re
import sqlite3
from contextlib import closing, contextmanager
from pathlib import Path
from uuid import UUID


@contextmanager
def reader(source):
    if ('sqlite' in source) == ('pg_service' in source):
        raise ValueError('select exactly one workflow database')
    if 'sqlite' in source:
        uri = Path(source['sqlite']).resolve(strict=True).as_uri()+'?mode=ro'
        with closing(sqlite3.connect(uri, uri=True)) as db:
            db.execute('PRAGMA trusted_schema=OFF')
            db.execute('PRAGMA query_only=ON')
            db.execute('BEGIN')
            yield db.execute
        return
    if not re.fullmatch('[a-zA-Z0-9_-]{1,64}',source['pg_service']):
        raise ValueError('invalid database service')
    try:
        import psycopg
    except ImportError:
        raise ValueError('install PostgreSQL connector dependencies') from None
    try:
        with psycopg.connect(service=source['pg_service'],connect_timeout=10) as db:
            db.execute('SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY')
            db.execute("SET LOCAL statement_timeout = '15s'")
            yield lambda sql, args: db.execute(sql.replace('?', '%s'),args)
    except psycopg.Error:
        raise ValueError('workflow database read failed') from None


def discover(sources, reports):
    workloads = {(r['app'], r['agent']): {row['scope']: row for row in r['rows']} for r in reports}
    applications = {app for app, _ in workloads}
    result, seen = [], set()
    for source in sources:
        app, user = str(UUID(source['app'])), source['user']
        instance = source.get('instance','')
        if 'instance' in source and not re.fullmatch('[a-zA-Z0-9_-]{1,64}',instance):
            raise ValueError('invalid instance identifier')
        if app not in applications or type(user) is not int or user <= 0 or (instance,app,user) in seen:
            raise ValueError('invalid workflow source')
        seen.add((instance,app,user))
        agents = {key: str(UUID(value)) for key,value in source.get('agents',{}).items()}
        servers = source.get('servers',{})
        for scopes in servers.values():
            if (not isinstance(scopes,list) or not scopes or len(set(scopes)) != len(scopes)
                    or any(not re.fullmatch(r'proxy:mcp:[a-z][a-z0-9_-]{0,62}',s) for s in scopes)):
                raise ValueError('invalid MCP scope list')
        with reader(source) as execute:
            owner = execute('SELECT disabled FROM users WHERE id=?',(user,)).fetchone()
            if owner is None:
                raise ValueError('unknown workflow owner')
            inventory = dict(execute('SELECT agent_id,enabled FROM agents WHERE user_id=?',(user,)))
            connectors = dict(execute('SELECT mcp_server_name,status FROM connectors WHERE user_id=?',(user,)))
            jobs = execute('SELECT agent_id,cron_id,enabled,mcp_servers FROM cron_jobs WHERE user_id=?',
                              (user,)).fetchall()
        paths = {}
        for name, cron, enabled, raw in jobs:
            names = json.loads(raw)
            if (not isinstance(names,list) or any(not isinstance(n,str) or not n.strip() for n in names)
                    or len(names)!=len(set(names))):
                raise ValueError('invalid selected servers')
            paths.setdefault(name,[]).extend((cron,bool(enabled),n) for n in names or [''])
        for name in sorted(set(inventory)|set(paths)|set(agents)):
            agent = agents.get(name,'')
            routes = workloads.get((app,agent))
            common = []
            if owner[0]:
                common.append('USER_DISABLED')
            if name not in inventory:
                common.append('AGENT_NOT_OWNED')
            elif not inventory[name]:
                common.append('AGENT_DISABLED')
            if not agent:
                common.append('AGENT_UNMAPPED')
            elif routes is None:
                common.append('WORKLOAD_MISSING')
            for cron, enabled, server in paths.get(name,[('',False,'')]):
                for scope in servers.get(server,['']) if server else ['']:
                    issues = common.copy()
                    if server:
                        if server not in connectors:
                            issues.append('SERVER_UNCONFIRMED')
                        elif connectors[server] != 'active':
                            issues.append('SERVER_INACTIVE')
                        if not scope:
                            issues.append('SERVER_UNMAPPED')
                        elif routes is not None:
                            row = routes.get(scope)
                            issues.extend(row['issues'] if row else ['NOT_VISIBLE'])
                    key = json.dumps(([instance] if instance else [])+[app,user,name,agent,cron,server,scope],separators=(',',':'))
                    result.append(dict(id=hashlib.sha256(key.encode()).hexdigest(), instance=instance,app=app,user=user,
                                       octop=name,agent=agent,cron=cron,enabled=enabled,server=server,
                                       scope=scope,issues=sorted(set(issues))))
    return sorted(result,key=lambda r:r['id'])


def changes(previous, current):
    def index(rows):
        return {r['id']:(r['enabled'],sorted(r['issues'])) for r in rows}
    old, new = index(previous), index(current)
    return dict(added=sorted(new.keys()-old.keys()), removed=sorted(old.keys()-new.keys()),
                changed=sorted(k for k in old.keys() & new.keys() if old[k]!=new[k]))
