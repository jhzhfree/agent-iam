import unittest
import uuid
from unittest.mock import Mock

import ldap3
import directory_sync as sync


class SyncTest(unittest.TestCase):
    def setUp(self):
        self.cfg = {'kind': 'ldap', 'source': 'north', 'base_dn': 'dc=test', 'active_attribute': 'enabled'}
        self.guid = uuid.uuid4()
        self.ad = {'objectGUID': [self.guid.bytes_le], 'sAMAccountName': [b'alice'],
                   'department': [b'Finance'], 'userAccountControl': [b'514']}

    def test_paged_directory(self):
        conn = ldap3.Connection(ldap3.Server('fixture'), client_strategy=ldap3.MOCK_SYNC)
        conn.bind()
        for i in range(251):
            conn.strategy.add_entry(f'uid=user{i},dc=test', {'objectClass': 'inetOrgPerson',
                'uid': f'user{i}', 'ou': 'Finance', 'entryUUID': str(uuid.uuid4()), 'enabled': 'TRUE'})
        people = sync.snapshot(conn, self.cfg)
        self.assertEqual(len(people), 251)
        self.assertTrue(all(p['active'] and p['externalId'].startswith('north:') for p in people))

    def test_ad_guid_and_disabled(self):
        person = sync.normalize({'kind': 'ad', 'source': 'east'}, self.ad)
        self.assertEqual(person['externalId'], 'east:' + str(self.guid))
        self.assertFalse(person['active'])

    def test_disable_without_department_still_uses_version(self):
        self.ad.pop('department')
        person = sync.normalize({'kind': 'ad', 'source': 'east'}, self.ad)
        old = dict(person, id=str(uuid.uuid4()), active=True, meta={'version': 'W/"7"'})
        send = Mock(return_value={'Resources': [old], 'totalResults': 1})
        self.assertEqual(sync.reconcile([person], send, True)['writes'], 1)
        self.assertEqual(send.call_args.args[-1], 'W/"7"')
        self.assertFalse(send.call_args.args[2]['Operations'][0]['value'])

    def test_failure_before_write(self):
        person = sync.normalize({'kind': 'ad', 'source': 'east'}, self.ad)
        send = Mock(return_value={'Resources': [], 'totalResults': 0})
        for people in [[], [person, person], [person]]:
            with self.assertRaises((ValueError, OverflowError)):
                sync.reconcile(people, send, True, 0)
        self.assertTrue(all(c.args[0]=='GET' for c in send.call_args_list))

    def test_referral_and_missing_page_control(self):
        conn = Mock(result={'result': 0}, response=[{'type': 'searchResRef'}])
        with self.assertRaises(ValueError):
            sync.snapshot(conn, self.cfg)
        conn.response = []
        with self.assertRaises(KeyError):
            sync.snapshot(conn, self.cfg)

    def test_never_merge_by_login(self):
        person = sync.normalize({'kind': 'ad', 'source': 'east'}, self.ad)
        send = Mock(side_effect=[{'Resources': [], 'totalResults': 0},
                                {'Resources': [{'externalId': 'other'}], 'totalResults': 1}])
        self.assertEqual(sync.reconcile([person], send, True)['writes'], 0)
        self.assertEqual(send.call_count, 2)

    def test_https_required(self):
        for value in ['http://iam.example.org', 'https://user@iam.example.org', 'https://iam.example.org/path']:
            with self.assertRaises(ValueError):
                sync.scim(value, 'dummy')


if __name__ == '__main__':
    unittest.main()
