"""Use only disposable IAM on loopback. Read the lab admin token from stdin."""
import sys
from pathlib import Path
from urllib.request import build_opener
from uuid import uuid4

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'connectors'))
from directory_sync import sync_groups, normalize, reconcile, transport, NoRedirect

token = sys.stdin.read()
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
