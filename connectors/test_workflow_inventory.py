import json
import os
import sqlite3
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

import asset_sync
from workflow_inventory import discover, changes


class WorkflowInventory(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.path = Path(tmp.name)/'octop.db'
        db = sqlite3.connect(self.path)
        self.addCleanup(db.close)
        self.db = db
        migrations = Path(os.getenv('OCTOP_DIR',Path(__file__).resolve().parents[2]/'Octop'))/'src/octop/infra/db/migrations'
        if migrations.exists():
            for name in ('001_initial.sql','002_cron_mcp_and_skill_packages.sql','013_connector_instances.sql'):
                db.executescript((migrations/name).read_text())
        else:
            db.executescript("""
              CREATE TABLE users(id,username,password_hash,role,created_at,disabled DEFAULT 0);
              CREATE TABLE agents(agent_id,user_id,name,created_at,updated_at,enabled DEFAULT 1);
              CREATE TABLE cron_jobs(cron_id,agent_id,user_id,schedule_spec,prompt,session_key,created_at,
                                     updated_at,mcp_servers,enabled DEFAULT 1);
              CREATE TABLE connectors(instance_id,user_id,kind,display_name,mcp_server_name,created_at,
                                      updated_at,status DEFAULT 'active');
            """)
        db.executescript("""
          INSERT INTO users(id,username,password_hash,role,created_at) VALUES
            (1,'one','secret','user',1),(2,'private','secret','user',1);
          INSERT INTO agents(agent_id,user_id,name,created_at,updated_at) VALUES
            ('sales',1,'one',1,1),('idle',1,'two',1,1),('private',2,'other',1,1);
          INSERT INTO cron_jobs(cron_id,agent_id,user_id,schedule_spec,prompt,session_key,created_at,updated_at,mcp_servers)
            VALUES('daily','sales',1,'*','secret','secret',1,1,'["erp","shared"]'),
                  ('private','private',2,'*','private','private',1,1,'[]');
          INSERT INTO connectors(instance_id,user_id,kind,display_name,mcp_server_name,created_at,updated_at)
            VALUES('internal',1,'erp','secret','erp',1,1),('private',2,'shared','private','shared',1,1);
        """)
        self.app,self.agent = str(uuid4()),str(uuid4())
        self.src = dict(app=self.app,user=1,sqlite=str(self.path),agents={'sales':self.agent},
                        servers={'erp':['proxy:mcp:orders']})
        self.reports = [dict(app=self.app,agent=self.agent,rows=[dict(scope='proxy:mcp:orders',issues=['LIVE_HASH'])])]

    def snapshot(self):
        return discover([self.src], self.reports)

    def test_isolation_and_gaps(self):
        before = self.path.read_bytes()
        rows = self.snapshot()
        self.assertEqual(self.path.read_bytes(),before)
        self.assertNotRegex(json.dumps(rows),'secret|private')
        self.assertEqual({r['server']:r['issues'] for r in rows},
                         {'erp':['LIVE_HASH'],'shared':['SERVER_UNCONFIRMED','SERVER_UNMAPPED'],
                          '':['AGENT_UNMAPPED']})
        self.assertEqual(self.snapshot(),rows)

    def test_drift(self):
        old = self.snapshot()
        self.db.executescript("""UPDATE agents SET enabled=0 WHERE agent_id='sales';
          UPDATE users SET disabled=1 WHERE id=1;
          UPDATE connectors SET status='inactive';
          UPDATE cron_jobs SET enabled=0,mcp_servers='["erp"]';""")
        new = self.snapshot()
        self.assertEqual(len(changes(old,new)['removed']),1)
        self.assertEqual(len(changes(old,new)['changed']),2)
        erp = next(r for r in new if r['server']=='erp')
        self.assertFalse(erp['enabled'])
        self.assertEqual(erp['issues'],['AGENT_DISABLED','LIVE_HASH','SERVER_INACTIVE','USER_DISABLED'])

    def test_bad_source(self):
        with self.assertRaises(ValueError):
            discover([self.src,self.src],self.reports)
        self.db.executescript("UPDATE cron_jobs SET mcp_servers='{}'")
        with self.assertRaises(ValueError):
            self.snapshot()
        self.src['user']=3
        with self.assertRaises(ValueError):
            self.snapshot()

    @patch('asset_sync.ssl.create_default_context')
    @patch('asset_sync.request')
    def test_report(self,request,context):
        token = self.path.parent/'token'
        token.write_text('fixture')
        job = dict(app=self.app,agent=self.agent,gateway='https://gateway',cert='cert',key='key')
        config = dict(token_file=token,iam='https://iam',jobs=[job],workflow_sources=[self.src])
        request.side_effect = [[],{'items':[]}]*2
        result = asset_sync.run(config)
        self.assertEqual(result['workflow_reviews'],3)
        self.assertEqual(result['gaps'],0)
        config['previous'] = self.path.parent/'previous'
        config['previous'].write_text(json.dumps(result))
        self.assertEqual(asset_sync.run(config)['workflow_changes'],dict(added=[],changed=[],removed=[]))

    @patch('asset_sync.ssl.create_default_context')
    @patch('asset_sync.request')
    def test_scheduled_refresh(self,request,context):
        from workflow_snapshot import refresh
        token = self.path.parent/'token'
        token.write_text('fixture')
        job = dict(app=self.app,agent=self.agent,gateway='https://gateway',cert='cert',key='key')
        config = dict(token_file=token,iam='https://iam',jobs=[job],workflow_sources=[self.src])
        request.side_effect = [[],{'items':[]}, [],{'items':[]}, OSError()]
        directory = self.path.parent/'output'
        self.assertEqual(refresh(config,directory),2)
        self.db.executescript("UPDATE cron_jobs SET enabled=0")
        self.assertEqual(refresh(config,directory),2)
        path = directory/'workflow-report.json'
        current = path.read_bytes()
        self.assertEqual(len(json.loads(current)['workflow_changes']['changed']),2)
        with self.assertRaises(OSError):
            refresh(config,directory)
        self.assertEqual(path.read_bytes(),current)
