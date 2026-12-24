import io
import contextlib
import unittest
from unittest.mock import Mock, patch
from directory_sync import credentials, machine_token
import scheduled


class ScheduleTests(unittest.TestCase):
    def test_renew(self):
        opener = Mock()
        opener.open.side_effect = [io.BytesIO(b'{"access_token":"one","token_type":"Bearer","expires_in":60}'),
                                   io.BytesIO(b'{"access_token":"two","token_type":"Bearer","expires_in":60}')]
        issue = credentials(opener, 'https://test.invalid/token', 'north', 'dummy', Mock(side_effect=[0, 29, 30]))
        self.assertEqual([issue(), issue(), issue()], ['one', 'one', 'two'])
        self.assertEqual(opener.open.call_count, 2)

    def test_untrusted_endpoint(self):
        with self.assertRaises(ValueError):
            machine_token({'source':'north', 'token_url':'http://localhost/token'}, 'dummy')

    def test_instance_mismatch(self):
        with self.assertRaises(ValueError):
            scheduled.run('east', {'source':'west'}, 'dummy')

    def test_failure_reports_counts_without_exception_text(self):
        cfg = {'source':'north', 'iam':'https://iam.example.org', 'groups':[{}], 'scheduled_apply':True}
        runs = Mock(return_value={'id':'run-1'})
        with patch.object(scheduled, 'machine_token'), patch.object(scheduled, 'read_ldap'), \
             patch.object(scheduled, 'scim', side_effect=[runs,Mock(),Mock()]), \
             patch.object(scheduled, 'reconcile', return_value={'counts':{},'writes':1,'changes':['private']}), \
             patch.object(scheduled, 'sync_groups', side_effect=ValueError('private')), \
             contextlib.redirect_stdout(io.StringIO()):
            with self.assertRaises(ValueError):
                scheduled.run('north', cfg, 'dummy')
        runs.assert_called_with('POST','/run-1',{'stage':'GROUPS','status':'FAILED',
                                                'changes':1,'conflicts':0,'writes':1})

    def test_rejected_start_prevents_source_read(self):
        cfg = {'source':'north', 'iam':'https://iam.example.org'}
        with patch.object(scheduled, 'machine_token'), patch.object(scheduled, 'read_ldap') as read, \
             patch.object(scheduled, 'scim', return_value=Mock(side_effect=PermissionError())):
            with self.assertRaises(PermissionError):
                scheduled.run('north', cfg, 'dummy')
            read.assert_not_called()

    def test_schedule(self):
        cfg = {'source':'north', 'iam':'https://iam.example.org', 'groups':[{}]}
        with patch.object(scheduled, 'machine_token'), patch.object(scheduled, 'read_ldap'), \
             patch.object(scheduled, 'scim'), patch.object(scheduled, 'reconcile') as users, \
             patch.object(scheduled, 'sync_groups') as groups, contextlib.redirect_stdout(io.StringIO()) as log:
            users.return_value = {'counts':{}, 'writes':0, 'changes':['sensitive']}
            self.assertEqual(scheduled.run('north', cfg, 'dummy'), 0)
            self.assertFalse(users.call_args.args[2])
            groups.assert_not_called()
            cfg['scheduled_apply'] = True
            users.return_value['counts'] = {'conflict':1}
            self.assertEqual(scheduled.run('north', cfg, 'dummy'), 2)
            groups.assert_not_called()
            users.return_value['counts'] = {}
            groups.return_value = {'writes':1, 'cost':2, 'changes':[{}]}
            self.assertEqual(scheduled.run('north', cfg, 'dummy'), 0)
            self.assertTrue(groups.call_args.args[3])
            self.assertNotIn('sensitive', log.getvalue())
