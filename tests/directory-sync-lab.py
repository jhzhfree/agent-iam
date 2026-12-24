"""Use only disposable IAM on loopback. Read the lab admin token from stdin."""
import sys, os, time
from urllib.error import HTTPError
from pathlib import Path
from urllib.request import build_opener
from uuid import uuid4

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'connectors'))
from directory_sync import credentials, sync_groups, normalize, reconcile, transport, NoRedirect

admin = sys.stdin.read()
env = dict(line.split('=',1) for line in (Path(os.environ['LAB_DIR'])/'.env').read_text().splitlines())
token = credentials(build_opener(NoRedirect()), 'http://localhost:8080/realms/management/protocol/openid-connect/token',
                    'lab', env['IAM_SYNC_SECRET'], time.monotonic)
send = transport(build_opener(NoRedirect()), "http://localhost:8081", token)
groups = transport(build_opener(NoRedirect()), "http://localhost:8081", token, "Groups")
row = {'objectGUID': [uuid4().bytes_le], 'sAMAccountName': [b'lab-ad'],
       'department': [b'Sales'], 'userAccountControl': [b'512']}


def run(apply=True):
    return reconcile([normalize({'kind':'ad','source':'lab'}, row)], send, apply)


assert run(False)['writes'] == 0
assert run()['counts'] == {'create': 1}
assert run()['counts'] == {'unchanged': 1}
row['department'] = [b'Engineering']
assert run()['counts'] == {'transfer': 1}
row['userAccountControl'] = [b'514']
assert run()['counts'] == {'disable': 1}
assert run()['writes'] == 0
row['userAccountControl'] = [b'512']
assert run()['counts'] == {'conflict': 1}
print('AD fixture to IAM SCIM preview, creation, transfer, disable and reactivation hold passed')

from urllib.error import HTTPError

def employee(name):
    return normalize({'kind':'ad','source':'lab'}, dict(row, objectGUID=[uuid4().bytes_le],
                     sAMAccountName=[name.encode()]))


first, second = employee('group-one'), employee('group-two')
assert reconcile([first, second], send, True)['writes'] == 2
group = {'name':'Connector team','members':[first,second]}
batch = {'lab:group:' + str(uuid4()):group}
assert sync_groups(batch,send,groups)['cost'] == 2
assert sync_groups(batch,send,groups,True)['writes'] == 1
assert sync_groups(batch,send,groups,True)['writes'] == 0
group['members'] = [first]


def concurrent(method, path='', data=None, version=None):
    if method == 'PATCH':
        data['Operations'][0]['value'][0]['version'] = 'W/"0"'
    return groups(method,path,data,version)


try:
    sync_groups(batch,send,concurrent,True)
    raise AssertionError('expected stale user rejection')
except HTTPError as e:
    assert e.code == 412
assert sync_groups(batch,send,groups)['cost'] == 1
assert sync_groups(batch,send,groups,True)['writes'] == 1
assert sync_groups(batch,send,groups,True)['writes'] == 0
print('SCIM group creation, stale member rollback, removal and idempotence passed')


def denied(call):
    try:
        call()
    except HTTPError as exc:
        assert exc.code in (401,403), exc.code
    else:
        raise AssertionError('expected isolation')


admin_send = transport(build_opener(NoRedirect()), 'http://localhost:8081', admin)
denied(lambda: transport(build_opener(NoRedirect()), 'http://localhost:8081', token())('GET'))
foreign = dict(first, externalId='east:'+str(uuid4()), userName='east-only')
denied(lambda: send('POST','',foreign))
other = admin_send('POST','',foreign)
denied(lambda: send('PATCH','/'+other['id'],{},other['meta']['version']))
denied(lambda: groups('POST','',{'externalId':'lab:group:'+str(uuid4()),'members':[
    {'value':other['id'],'version':other['meta']['version']}]}))
assert send('GET','?filter=userName+eq+%22east-only%22')['Resources']==[{'occupied':True}]
print('Machine token admin isolation, source checks and redacted login collision passed')

from urllib.request import Request
import json
runs = transport(build_opener(NoRedirect()), "http://localhost:8081", token, "Runs")
def control(path='', data=None):
    req = Request('http://localhost:8081/api/v1/admin/directory/sources'+path,
        data=json.dumps(data).encode() if data else None, method='PUT' if data else 'GET',
        headers={'Authorization':'Bearer '+admin, 'Content-Type':'application/json'})
    with build_opener(NoRedirect()).open(req,timeout=10) as response:
        return json.load(response)


def conflict(call):
    try:
        call()
    except HTTPError as exc:
        assert exc.code == 409
    else:
        raise AssertionError('expected conflict')


start = lambda: runs('POST','',{'applying':False})['id']
job = start()
conflict(start)
finish = lambda: runs('POST','/'+job,dict(status='CONFLICT', stage='USERS', changes=1, conflicts=1, writes=0))
finish()
conflict(finish)
assert control()[0]['source']=='lab'
assert control('/lab/runs')[0]['status']=='CONFLICT'
control('/lab',dict(enabled=False,revision=1))
denied(start)
denied(lambda: send('GET','?filter=userName+eq+%22east-only%22'))
conflict(lambda: control('/lab',dict(enabled=True,revision=1)))
control('/lab',dict(enabled=True,revision=2))
job = start()
runs('POST','/'+job,dict(status='SUCCESS',stage='GROUPS',changes=0,conflicts=0,writes=0))
assert len(control('/lab/runs'))==2
print('Source pause, resume, stale revision, concurrent run and history passed')
