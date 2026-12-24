import unittest
import uuid
from unittest.mock import Mock

import ldap3
import directory_sync as sync


class GroupTest(unittest.TestCase):
    def setUp(self):
        self.group = uuid.uuid4()
        self.user = uuid.uuid4()
        self.dn = 'uid=alice,dc=test'
        self.spec = {'dn': 'cn=sales,dc=test', 'uuid': str(self.group)}
        self.cfg = {'kind': 'ldap', 'source': 'north', 'base_dn': 'dc=test',
                    'active_attribute': 'enabled', 'groups': [self.spec]}
        self.conn = ldap3.Connection(ldap3.Server('fixture'), client_strategy=ldap3.MOCK_SYNC)
        self.conn.bind()
        self.conn.strategy.add_entry(self.dn, {'objectClass': 'inetOrgPerson',
            'uid': 'alice', 'ou': 'Sales', 'entryUUID': str(self.user), 'enabled': 'TRUE'})
        self.conn.strategy.add_entry(self.spec['dn'], {'objectClass': 'groupOfNames',
            'cn': 'sales', 'entryUUID': str(self.group), 'member': [self.dn]})
        self.uid = str(uuid.uuid4())
        self.key = 'north:group:' + str(self.group)
        self.person = {'active': True, 'externalId': 'north:' + str(self.user), 'userName':'alice',
                       'id':self.uid, 'meta':{'version':'W/"1"'}, sync.EXT:{'department':'Sales'}}
        self.old = {'externalId':self.key, 'id':str(uuid.uuid4()), 'displayName':'sales',
                    'meta':{'version':'W/"1"'}, 'members':[{'value':self.uid, 'current':True,
                    'externalId': self.person['externalId']}]}

    def test_resolve_and_noop(self):
        result = sync.group_snapshot(self.conn, self.cfg)
        self.assertEqual(result[self.key]['members'][0]['externalId'], self.person['externalId'])
        self.assertEqual(self.apply(result)['writes'], 0)

    def apply(self, result, **opts):
        def api(item):
            def get(method, path):
                self.assertEqual(method, 'GET')
                return {'Resources':[item], 'totalResults':1}
            return get
        return sync.sync_groups(result, api(self.person), api(self.old), True, **opts)

    def test_no_stale_regrant(self):
        self.old['members'][0]['current'] = False
        with self.assertRaises(ValueError):
            self.apply(sync.group_snapshot(self.conn, self.cfg))

    def test_wrong_group(self):
        self.spec['uuid'] = str(uuid.uuid4())
        with self.assertRaises(ValueError):
            sync.group_snapshot(self.conn, self.cfg)

    def test_unknown_dn(self):
        self.conn.modify(self.spec['dn'], {'member': [(ldap3.MODIFY_ADD, ['uid=missing,dc=test'])]})
        with self.assertRaisesRegex(sync.GroupError, 'unresolved DN'):
            sync.group_snapshot(self.conn, self.cfg)

    def test_membership_budget(self):
        self.old['members'] = []
        with self.assertRaises(OverflowError):
            self.apply(sync.group_snapshot(self.conn, self.cfg), limit=0)

    def test_no_mixed_source(self):
        self.old['members'][0]['externalId'] = 'other:staff'
        with self.assertRaises(ValueError):
            self.apply(sync.group_snapshot(self.conn, self.cfg))

    def test_clear_needs_explicit_flag(self):
        result = sync.group_snapshot(self.conn, self.cfg)
        result[self.key]['members'][0]['active'] = self.person['active'] = False
        with self.assertRaises(ValueError):
            self.apply(result)

    def test_ad_ranges(self):
        cfg = dict(self.cfg, kind='ad')
        entry = {'objectGUID': [self.group.bytes_le], 'cn': [b'sales'], 'member': [self.dn.encode()]}
        conn = Mock(result={'result': 0}, response=[{'type':'searchResEntry','raw_attributes':entry}])
        def fill(_, __, people):
            people[self.dn] = self.person
        from unittest.mock import patch
        with patch.object(sync, 'snapshot', side_effect=fill):
            self.assertIn(self.key, sync.group_snapshot(conn, cfg))
            entry['member;range=0-999'] = entry['member']
            with self.assertRaises(ValueError):
                sync.group_snapshot(conn, cfg)


if __name__ == '__main__':
    unittest.main()
