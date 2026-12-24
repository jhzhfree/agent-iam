"""Run against a disposable PostgreSQL service with Octop migrations available."""
import os
import unittest
from pathlib import Path
from uuid import uuid4

from workflow_inventory import discover, reader


@unittest.skipUnless(os.getenv('IAM_TEST_PG_SERVICE'), 'requires disposable Octop PostgreSQL service')
class PostgresInventory(unittest.TestCase):
    def test_snapshot(self):
        import psycopg
        service = os.environ['IAM_TEST_PG_SERVICE']
        migrations = Path(os.getenv('OCTOP_DIR',Path(__file__).resolve().parents[2]/'Octop'))/'src/octop/infra/db/migrations'
        with psycopg.connect(service=service) as db:
            for file in ['001_initial','002_cron_mcp_and_skill_packages','013_connector_instances']:
                db.execute((migrations/(file+'.pg.sql')).read_text())
            db.execute("""
              INSERT INTO users(id,username,password_hash,role,created_at) VALUES
                (1,'owner','fixture','user',1),(2,'private','fixture','user',1);
              INSERT INTO agents(agent_id,user_id,name,created_at,updated_at) VALUES
                ('sales',1,'sales',1,1),('private',2,'private',1,1);
              INSERT INTO cron_jobs(cron_id,agent_id,user_id,schedule_spec,prompt,session_key,created_at,updated_at,mcp_servers)
                VALUES('daily','sales',1,'*','hidden','hidden',1,1,'["erp"]');
              INSERT INTO connectors(instance_id,user_id,kind,display_name,mcp_server_name,created_at,updated_at)
                VALUES('erp1',1,'erp','erp','erp',1,1);
            """)
        app,agent = str(uuid4()),str(uuid4())
        src = dict(app=app,user=1,pg_service=service,instance='east',
                   agents={'sales':agent},servers={'erp':['proxy:mcp:orders']})
        reports = [dict(app=app,agent=agent,rows=[dict(scope='proxy:mcp:orders',issues=[])])]
        with reader(src) as execute:
            self.assertEqual(execute('SHOW transaction_read_only',()).fetchone()[0],'on')
            self.assertEqual(execute('SHOW transaction_isolation',()).fetchone()[0],'repeatable read')
        links = discover([src,dict(src,instance='west')],reports)
        self.assertEqual(len(links),2)
        self.assertEqual({r['instance'] for r in links},{'east','west'})
        self.assertNotEqual(links[0]['id'],links[1]['id'])
        self.assertEqual(links[0]['issues'],[])
        self.assertNotRegex(str(links),'private|hidden')
        with self.assertRaises(ValueError):
            discover([src,src],reports)
        with self.assertRaises(ValueError):
            discover([dict(src,sqlite='invalid')],reports)
