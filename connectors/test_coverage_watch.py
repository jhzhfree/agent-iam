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
