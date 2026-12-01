import {test} from 'node:test';import assert from 'node:assert/strict';import {createServer} from 'node:http';import {spawn} from 'node:child_process';import {once} from 'node:events';
async function listen(s){await new Promise(r=>s.listen(0,'127.0.0.1',r));return s.address().port}
async function close(s){await new Promise(r=>s.close(r))}
test('demo MCP checks application verifier, tools scope, local user and asset independently',async()=>{
 let verifierCalls=0;
 const verifier=createServer(async(req,res)=>{let text='';for await(const c of req)text+=c;const b=JSON.parse(text);verifierCalls++;if(req.headers['x-app-secret']!=='fixture-app-secret'||req.headers['x-app-id']!=='app1'||b.token==='agk_wrong'){res.writeHead(401);res.end();return}res.writeHead(200,{'content-type':'application/json'});res.end(JSON.stringify({active:true,local_subject:b.token==='agk_unknown'?'unknown':'ops',scopes:b.token==='agk_no_scope'?[]:['bastion:asset:read'],auth_method:'API_KEY'}))});
 const vp=await listen(verifier),temporary=createServer();const port=await listen(temporary);await close(temporary);const resource='http://127.0.0.1:'+port+'/mcp';
 const child=spawn(process.execPath,['examples/demo-mcp/server.mjs'],{env:{...process.env,APP_ID:'app1',APP_SECRET:'fixture-app-secret',CONTROL_BASE:'http://127.0.0.1:'+vp,RESOURCE_URL:resource,AGENT_ISSUER:'http://localhost:8080/realms/agents'},stdio:['ignore','pipe','pipe']});
 try{await Promise.race([once(child.stdout,'data'),once(child,'exit').then(()=>{throw Error('Demo exited')}),new Promise((_,reject)=>setTimeout(()=>reject(Error('Demo startup timeout')),3000))]);
  const send=(token,method,params)=>fetch(resource,{method:'POST',headers:{...(token?{Authorization:'Bearer '+token}:{}),'Content-Type':'application/json'},body:JSON.stringify({jsonrpc:'2.0',id:1,method,params})});
  assert.equal((await send(null,'tools/list')).status,401);assert.equal(verifierCalls,0);
  assert.equal((await send('agk_wrong','tools/list')).status,401);
  assert.equal((await send('agk_unknown','tools/list')).status,403);
  const visible=await (await send('agk_good','tools/list')).json();assert.equal(visible.result.tools[0].name,'query_asset');
  const hidden=await (await send('agk_no_scope','tools/list')).json();assert.deepEqual(hidden.result.tools,[]);
  for(const [token,asset] of [['agk_good','server-002'],['agk_no_scope','server-001']]){const r=await (await send(token,'tools/call',{name:'query_asset',arguments:{asset_id:asset}})).json();assert.equal(r.result.isError,true)}
  const ok=await (await send('agk_good','tools/call',{name:'query_asset',arguments:{asset_id:'server-001'}})).json();assert.equal(JSON.parse(ok.result.content[0].text).local_subject,'ops');
 }finally{child.kill();await once(child,'exit');await close(verifier)}
});
