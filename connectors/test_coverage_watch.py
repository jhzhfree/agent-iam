import unittest
from unittest.mock import patch
from coverage_watch import evaluate, sweep


class CoverageWatch(unittest.TestCase):
    def test_union_and_drift(self):
        live = dict(scope='proxy:mcp:ticket', route_hash='h', execution_mode='autonomous', issues=[])
        route = dict(scope=live['scope'], agent_id='a', declared=True, policy_enabled=True,
                     finding='VERIFIED', covered=True, fleet='MATCH', expected_hash='h', expected_mode='autonomous')
        report = dict(app='erp', agent='a', rows=[live], unmapped=[])
        inventory = dict(members=[dict(agent_id='a', state='DUE')], routes=[route, dict(route, agent_id='other', scope='private')])
        self.assertEqual(evaluate(report, inventory)['verified'], 1)
        self.assertEqual(evaluate(report, inventory)['review'], 'DUE')
        inventory['members'][0]['blocked'] = live['scope']
        self.assertEqual(evaluate(report, inventory)['review'], 'CONFLICT')
        route['expected_hash'] = 'changed'
        self.assertEqual(evaluate(report, inventory)['gaps'][0]['issues'], ['LIVE_HASH'])
        inventory['routes'].append(dict(route, scope='proxy:api:orders'))
        report['rows'].append(dict(live, scope='proxy:agent:helper'))
        result = evaluate(report, inventory)
        self.assertEqual((result['verified'], result['discovered']), (0, 3))
        self.assertNotIn('private', str(result))

    @patch('coverage_watch.asset_sync.request', return_value={'routes': [], 'members': []})
    @patch('coverage_watch.asset_sync.run')
    def test_empty_is_not_verified(self, run, request):
        run.return_value = dict(workloads=[dict(app='app', agent='agent', rows=[], unmapped=[])])
        config = dict(token_file=__file__, iam='https://example.invalid')
        self.assertEqual(sweep(config)['status'], 'GAPS')
        run.assert_called_once_with(config)
        self.assertEqual(len(request.call_args.args), 4)


class ReleaseGate(unittest.TestCase):
    def setUp(self):
        from uuid import uuid4
        self.app, self.agent = str(uuid4()), str(uuid4())
        self.member = dict(agent_id=self.agent, scopes='proxy:api:orders', enabled=True, eligibility='MATCH',
                           state='CURRENT', linked=False, valid_until=None)
        self.entry = dict(app=self.app, agent=self.agent, scope='proxy:api:orders',
                          reference='CHG-1', route_hash='a'*64, execution_mode='autonomous')
        self.plan = dict(version=1, entries=[self.entry])
        self.route = dict(agent_id=self.agent, scope=self.entry['scope'], declared=True,
                          policy_enabled=True, required=True, covered=True, finding='VERIFIED',
                          fleet='MATCH', expected_mode='autonomous', expected_hash='a'*64)
        self.live = dict(scope=self.entry['scope'], execution_mode='autonomous',
                         route_hash='a'*64, issues=[])
        self.inventory = dict(members=[self.member], routes=[self.route], sync=[])
        self.report = dict(app=self.app, agent=self.agent, rows=[self.live], unmapped=[])

    def check(self):
        with patch('coverage_watch.asset_sync.run', return_value=dict(workloads=[self.report])), \
             patch('coverage_watch.asset_sync.request', return_value=self.inventory):
            return sweep(dict(iam='https://example.invalid',token_file=__file__), self.plan)

    def test_delegation(self):
        self.assertEqual(self.check()['status'], 'VERIFIED')
        self.entry['execution_mode'] = self.live['execution_mode'] = self.route['expected_mode'] = 'on_behalf_of'
        self.assertIn('USER_NOT_LINKED',str(self.check()['release_blockers']))
        self.member['linked'] = True
        self.assertEqual(self.check()['status'], 'VERIFIED')

    def test_scope_ceiling(self):
        self.member.update(role_name='buyer',role_scopes='proxy:api:orders_archive')
        self.assertIn('OUTSIDE_ROLE',str(self.check()))
        self.member['role_scopes']='proxy:mcp:lookup proxy:api:orders'
        self.assertEqual(self.check()['status'],'VERIFIED')
        self.member['scopes']='proxy:api:orders_archive'
        self.assertIn('OUTSIDE_BINDING',str(self.check()))

    def test_identity(self):
        for changes in [dict(enabled=False), dict(state='DUE'), dict(blocked='proxy:api:orders'),
                        dict(valid_until='2020-01-01T00:00:00Z'),dict(eligibility='MISMATCH')]:
            with self.subTest(changes=changes), patch.dict(self.member,changes):
                self.assertEqual(self.check()['status'],'GAPS')
        self.inventory['sync'].append(dict(agent_id=self.agent))
        self.assertIn('REVOCATION_PENDING',str(self.check()))

    def test_independent_inventory(self):
        from uuid import uuid4
        with patch.dict(self.entry, execution_mode='on_behalf_of',route_hash='b'*64):
            result = self.check()
            self.assertIn('APPROVED_MODE_DRIFT',str(result))
            self.assertIn('APPROVED_HASH_DRIFT',str(result))
        self.plan['entries'].append(dict(self.entry, agent=str(uuid4())))
        self.assertIn('MISSING_WORKLOAD',str(self.check()))
        self.plan['entries'] = [dict(self.entry,scope='proxy:mcp:orders')]
        result = self.check()
        self.assertIn('MISSING_SCOPE',str(result))
        self.assertIn('OUTSIDE_APPROVAL',str(result))

    def test_invalid_approval(self):
        for entries in [[], [self.entry]*2, [dict(self.entry,execution_mode='auto')]]:
            self.plan['entries'] = entries
            with self.assertRaises(ValueError):
                self.check()
