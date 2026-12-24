"""Check the actual generated import and reject common policy regressions."""
from pathlib import Path
from copy import deepcopy
import json
import runpy
import subprocess
import shutil
import sys
import tempfile
import unittest

root = Path(__file__).resolve().parents[1]
validate = runpy.run_path(root / 'deploy/check-workforce-mfa.py')['validate']


class TemplateTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        with tempfile.TemporaryDirectory() as tmp:
            deploy = Path(tmp) / 'deploy'
            deploy.mkdir()
            shutil.copy(root / 'deploy/init.py', deploy)
            subprocess.run([sys.executable, deploy / 'init.py'], stdout=subprocess.DEVNULL, check=True)
            cls.realm = json.loads((deploy / 'generated/workforce-realm.json').read_text())

            cls.admin = json.loads((deploy / 'generated/management-realm.json').read_text())
            cls.agents = json.loads((deploy / 'generated/agents-realm.json').read_text())

    def test_realm_isolation(self):
        self.assertEqual(validate(self.admin, 'management'), [])
        self.assertTrue(validate(self.admin, 'workforce'))
        self.assertTrue(validate(self.realm, 'management'))
        self.assertNotIn('browserFlow', self.agents)
        self.assertFalse(self.agents['clients'][0]['standardFlowEnabled'])

    def test_admin_policy(self):
        for key, value in [('rememberMe', True), ('ssoSessionIdleTimeout', 901),
                           ('ssoSessionMaxLifespan', 28801), ('accessTokenLifespan', 0),
                           ('adminEventsEnabled', False), ('eventsEnabled', False),
                           ('browserFlow', 'workforce-browser')]:
            with self.subTest(setting=key):
                self.assertTrue(validate({**self.admin, key: value}, 'management'))
        candidate = deepcopy(self.admin)
        candidate['authenticationFlows'][1]['authenticationExecutions'].pop()
        self.assertTrue(validate(candidate, 'management'))

    def test_default(self):
        self.assertEqual(validate(self.realm), [])

    def test_invalid_templates(self):
        for mutate in (
            lambda r: r.update(browserFlow='browser'),
            lambda r: r.update(otpPolicyCodeReusable=True),
            lambda r: r['authenticationFlows'][1]['authenticationExecutions'][1].update(requirement='OPTIONAL'),
            lambda r: r['authenticationFlows'][0]['authenticationExecutions'].pop(),
            lambda r: r['clients'][0].update(directAccessGrantsEnabled=True),
            lambda r: r['clients'][0].update(authenticationFlowBindingOverrides={'browser': 'other'}),
            lambda r: r['clients'][0].update(attributes={}),
        ):
            candidate = deepcopy(self.realm)
            mutate(candidate)
            self.assertTrue(validate(candidate))


if __name__ == '__main__':
    unittest.main()
