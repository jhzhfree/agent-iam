import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
from uuid import uuid4

import asset_sync as sync


class Inventory(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.scope = 'proxy:api:orders'
        self.job = dict(app=str(uuid4()), agent=str(uuid4()), gateway='https://gw', cert='cert', key='key')
        self.route = dict(scope=self.scope, alias='orders', kind='api', route_hash='a'*64,
                          execution_mode='on_behalf_of')
        self.base = dict(agent_id=self.job['agent'], required=True, scope=self.scope,
                         finding='VERIFIED', expected_hash='a'*64, expected_mode='on_behalf_of')
        self.approval = dict(route_hash='a'*64, execution_mode='on_behalf_of', reference='CHG-1')

    def file(self, name, data):
        path = self.root/name
        path.write_text(json.dumps(data))
        return str(path)

    def test_import(self):
        api = self.file('api', {'openapi':'3.1.0','paths':{'/orders':{'get':{'operationId':'list'}}}})
        tools = self.file('tools', {'result':{'tools':[{'name':'search'}]}})
        self.job.update(openapi=[api], mcp=[tools], octop=self.file('ops', {'orders':'autonomous'}),
                        map={'api:list':self.scope, 'octop:orders':self.scope})
        report = sync.compare(self.job, [self.route], [self.base])
        self.assertEqual(report['unmapped'], ['mcp:search'])
        self.assertEqual(report['rows'][0]['issues'], ['OCTOP_MODE'])
        self.assertEqual(report['rows'][0]['sources'], ['api:list','octop:orders'])

    def test_isolation_and_drift(self):
        other = dict(self.base, agent_id=str(uuid4()))
        report = sync.compare(self.job, [self.route], [other])
        self.assertEqual(report['rows'][0]['issues'], ['UNMANAGED'])
        self.assertEqual(sync.compare(self.job, [], [self.base])['rows'][0]['issues'], ['NOT_VISIBLE'])
        self.base.update(expected_hash='b'*64, expected_mode='autonomous')
        row = sync.compare(self.job, [self.route], [self.base])['rows'][0]
        self.assertTrue(row['verified'])
        self.assertEqual(row['issues'], ['LIVE_HASH','LIVE_MODE'])

    def test_safe_create(self):
        report = sync.compare(self.job, [self.route], [])
        approved = {self.scope:self.approval}
        self.assertEqual(list(sync.plan(report, approved))[0]['revision'], 0)
        with self.assertRaises(sync.PlanError):
            list(sync.plan(sync.compare(self.job,[self.route],[self.base]), approved))
        self.approval.update(route_hash='b'*64)
        with self.assertRaises(ValueError):
            list(sync.plan(report, approved))

    def test_ambiguous(self):
        with self.assertRaises(ValueError):
            sync.decode('{"a":1,"a":2}')
        with self.assertRaises(ValueError):
            sync.compare(self.job, [self.route]*2, [])
        self.job.update(mcp=[self.file('tools', {'tools':[], 'nextCursor':'more'})])
        with self.assertRaises(ValueError):
            sync.compare(self.job, [], [])
        with self.assertRaises(ValueError):
            sync.request('http://example.org','/',None)

    @patch('asset_sync.ssl.create_default_context')
    @patch('asset_sync.request')
    def test_snapshot(self, request, context):
        self.job['approved'] = {self.scope:self.approval}
        config = dict(jobs=[self.job], iam='https://iam',token_file=self.file('token', 'fixture'))
        request.side_effect = [[self.route], {'items':[]}, [self.route], {'items':[]}, {'revision':1},
                               [self.route], {'items':[self.base]}]
        first = sync.run(config)
        self.assertEqual(first['gaps'],1)
        self.assertEqual(request.call_count,2)
        self.assertEqual(sync.run(config,True)['created_after_snapshot'],1)
        config['previous'] = self.file('previous',first)
        last = sync.run(config)
        self.assertEqual(last['changes'][0]['cleared'],[self.scope+' UNMANAGED'])
        self.assertEqual(last['aligned'],1)
        self.assertEqual(last['gaps'],0)

    def test_https_transport(self):
        import ssl
        import subprocess
        import threading
        from http.server import BaseHTTPRequestHandler, HTTPServer

        cert, key = self.root/'cert.pem', self.root/'key.pem'
        subprocess.run(['openssl','req','-x509','-newkey','rsa:2048','-nodes','-days','1',
                        '-subj','/CN=localhost','-addext','subjectAltName=IP:127.0.0.1',
                        '-keyout',key,'-out',cert], check=True, stderr=subprocess.DEVNULL)
        calls = []
        route = self.route

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_GET(self):
                calls.append((self.path, self.headers.get('Authorization'), bool(self.connection.getpeercert())))
                self.send_response(200)
                self.end_headers()
                self.wfile.write(json.dumps([route] if self.path.endswith('/routes') else {'items':[]}).encode())

            def do_PUT(self):
                calls.append(json.loads(self.rfile.read(int(self.headers['Content-Length']))))
                self.send_response(200)
                self.end_headers()
                self.wfile.write(b'{"revision":1}')

        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(cert, key)
        tls.load_verify_locations(cert)
        tls.verify_mode = ssl.CERT_OPTIONAL
        with HTTPServer(('127.0.0.1',0), Handler) as server:
            server.socket = tls.wrap_socket(server.socket, server_side=True)
            origin = 'https://127.0.0.1:'+str(server.server_port)
            self.job.update(gateway=origin, cert=cert, key=key, ca=cert, approved={self.scope:self.approval})
            token = self.root/'token'
            token.write_text('fixture')
            thread = threading.Thread(target=server.serve_forever)
            thread.start()
            try:
                self.job.pop('approved')
                entry = dict(app=self.job['app'], agent=self.job['agent'], scope=self.scope, **self.approval)
                sync.run(dict(iam=origin,iam_ca=cert,token_file=token,jobs=[self.job]),
                         True, dict(version=1, entries=[entry]))
            finally:
                server.shutdown()
                thread.join()
        self.assertEqual(calls[0],('/api/v1/security/proxy/routes',None,True))
        self.assertEqual(calls[1],('/api/v1/admin/applications/'+self.job['app']+'/coverage','Bearer fixture',False))
        self.assertEqual(calls[2]['revision'],0)

    @patch('asset_sync.ssl.create_default_context')
    @patch('asset_sync.request')
    def test_console_plan(self, request, context):
        config = dict(jobs=[self.job], iam='https://iam', token_file=self.file('token','fixture'))
        entry = dict(app=self.job['app'], agent=self.job['agent'], scope=self.scope, **self.approval)
        document = dict(version=1, entries=[entry])
        request.side_effect = [[self.route], {'items':[]}, [self.route], {'items':[]}, {'revision':1}]
        result = sync.run(config, document=document)
        self.assertEqual(result['preflight_count'],1)
        self.assertEqual(result['created_after_snapshot'],0)
        self.assertEqual(request.call_count,2)
        result = sync.run(config, True, document)
        self.assertEqual(result['created_after_snapshot'],1)
        self.assertEqual(request.call_args.args[-1]['reference'],'CHG-1')

    @patch('asset_sync.ssl.create_default_context')
    @patch('asset_sync.request')
    def test_console_reject_before_any_write(self, request, context):
        config = dict(jobs=[self.job], iam='https://iam', token_file=self.file('token','fixture'))
        entry = dict(app=self.job['app'], agent=self.job['agent'], scope=self.scope, **self.approval)
        for entries,items in [
            ([entry,entry], []), ([entry,dict(entry,app=str(uuid4()))], []),
            ([dict(entry,route_hash='0'*64)], []), ([dict(entry,execution_mode='autonomous')], []),
            ([entry], [self.base]), ([dict(entry,revision=1)], [])]:
            request.reset_mock()
            request.side_effect = [[self.route], {'items':items}]
            with self.assertRaises((ValueError,KeyError)):
                sync.run(config, True, dict(version=1, entries=entries))
            self.assertLessEqual(request.call_count,2)
        self.job['approved'] = {self.scope:self.approval}
        with self.assertRaises(ValueError):
            sync.run(config, True, dict(version=1,entries=[entry]))
