"""Use only disposable IAM on loopback. Read the lab admin token from stdin."""
import sys
from pathlib import Path
from urllib.request import build_opener
from uuid import uuid4

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'connectors'))
from directory_sync import normalize, reconcile, transport, NoRedirect

send = transport(build_opener(NoRedirect()), 'http://localhost:8081', sys.stdin.read())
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
