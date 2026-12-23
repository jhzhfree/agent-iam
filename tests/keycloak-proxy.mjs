import assert from 'node:assert/strict'
import {readFileSync,writeFileSync,existsSync} from 'node:fs'
import {randomUUID,randomBytes} from 'node:crypto'
import {request} from 'node:https'
import {login} from './lab-login.mjs'
import {AgentClient,enroll,generateKeys,proof,saveIdentity} from '../sdk/typescript/src/index.ts'

const {LAB_DIR:dir,GATEWAY_DIR:gateway}=process.env
const {chromium}=await import(gateway+'/web/node_modules/playwright/index.mjs')
const base='http://localhost:8081'
const admin=await login(chromium,dir)
console.log('Management PKCE passed')
async function manage(path,method,params){
  const r=await fetch(base+'/api/v1/admin/'+path,{method,redirect:'error',
    headers:{Authorization:'Bearer '+admin,'Content-Type':'application/json'},body:JSON.stringify(params)})
  assert.ok(r.ok,path+' returned '+r.status)
  return r.json()
}
const resource='https://127.0.0.1:18443/api/v1/security/proxy'
const scope='proxy:llm:chat'
const file=dir+'/fixture.json'
async function provision(){
  if(existsSync(file))return JSON.parse(readFileSync(file,'utf8'))
  const agent=await manage('agents','POST',{name:'Integration agent',mode:'DPOP'})
  const app=await manage('applications','POST',{name:'Integration proxy',resource,mode:'DPOP'})
  const fixture={agent,app}
  writeFileSync(file,JSON.stringify(fixture),{mode:0o600,flag:'wx'})
  return fixture
}
const {agent,app}=await provision()
const policy=enabled=>manage('applications/'+app.id+'/gateway-access/'+scope,'PUT',{enabled,require_dpop:true})
await manage('agents/'+agent.id+'/bindings/'+app.id,'PUT',{local_subject:'analyst',scopes:scope+' proxy:mcp:ticket'})
await manage('applications/'+app.id+'/gateway-access/proxy:mcp:ticket','PUT',{enabled:true,require_dpop:true})
await policy(true)
const invite=await manage('enrollments','POST',{agent_id:agent.id,app_id:app.id})
const keys=generateKeys()
const identity=await enroll(base,invite.enrollment_code,keys,'http://localhost:8080/realms/agents',true)
assert.equal(identity.resource,resource)
assert.equal(identity.agent_id,agent.id)
console.log('Enrollment passed')
const client=new AgentClient(identity,keys,true)
const token=await client.token()
console.log('DPoP issuance passed')

// A replayed proof must be rejected even while its access token is active.
const bound=proof(keys.dpop,'POST',resource,token)
async function verify(value){
  const result=await fetch(base+'/api/v1/verify',{method:'POST',redirect:'error',
    headers:{'X-App-Id':app.id,'X-App-Secret':app.verifier_secret,'Content-Type':'application/json'},
    body:JSON.stringify({method:'POST',uri:resource,scheme:'DPoP',token,proof:value,gateway_scope:scope})})
  await result.arrayBuffer()
  return result.status
}
assert.equal(await verify(bound),200)
assert.equal(await verify(bound),401)
assert.equal(await verify(proof(keys.dpop,'GET',resource,token)),401)
console.log('Proof replay and wrong-method checks passed')

import {spawn,execFileSync} from 'node:child_process'
import {createServer} from 'node:http'
import {once} from 'node:events'
import {setTimeout as wait} from 'node:timers/promises'
import {invokeProxy} from '../sdk/typescript/src/proxy.ts'

const load=name=>JSON.parse(readFileSync(gateway+'/deploy/security/'+name+'.example.json','utf8'))
const mapping=load('proxy-policy')
const analyst=mapping['spiffe://demo.local/analyst']
analyst.agent_id=agent.id
analyst.application_id=app.id
const routes=load('registry')
routes.app_id=app.id
routes.routes=routes.routes.filter(route=>route.kind==='llm')
const liveEAC=process.env.LAB_EAC_ORIGIN
if(liveEAC)assert.match(liveEAC,/^http:\/\/127\.0\.0\.1:\d+$/)
const upstreamKey=randomBytes(24).toString('base64url')
analyst.tools.push(...load('eac-proxy-policy')['spiffe://demo.local/analyst'].tools)
const ticket=load('eac-registry').routes[0]
ticket.eac.agent_id=agent.id
routes.routes.push(ticket)
let writes=0, savedKey
let calls=0
const fixture=createServer(async(req,res)=>{
  const tool=req.url.startsWith('/v1/')
  assert.ok(req.headers.authorization===(tool?'DPoP ':'Bearer ')+upstreamKey)
  assert.ok(Boolean(req.headers.dpop)===tool && !req.headers['x-app-secret'])
  let raw=''
  for await (const part of req) raw+=part
  if(req.url==='/v1/call/desk/submit'){
    assert.equal(req.method,'POST')
    assert.deepEqual(JSON.parse(raw),{title:'maintenance'})
    savedKey=req.headers['idempotency-key']
    writes++
    return res.destroy()
  }
  if(req.url==='/v1/receipt/desk/submit'){
    assert.equal(req.method,'GET')
    assert.ok(savedKey && savedKey===req.headers['idempotency-key'])
    return res.end(JSON.stringify({status:'SUCCESS',invocationId:'a'.repeat(48)}))
  }
  assert.equal(JSON.parse(raw).model,'fixture')
  calls++
  res.setHeader('content-type','application/json')
  res.end(JSON.stringify({choices:[{message:{content:'accepted'}}]}))
})
fixture.listen(0,'127.0.0.1')
await once(fixture,'listening')
routes.routes[0].endpoint='http://127.0.0.1:'+fixture.address().port+'/llm'
ticket.endpoint=liveEAC || 'http://127.0.0.1:'+fixture.address().port
const tlsDir=dir+'/tls/'
const tls={ca:readFileSync(tlsDir+'ca.crt'),cert:readFileSync(tlsDir+'analyst.crt'),key:readFileSync(tlsDir+'analyst.key')}
const env={PATH:process.env.PATH,AIGW_DATABASE_URL:process.env.AIGW_DATABASE_URL,
  SEC_CLIENT_CA:tlsDir+'ca.crt',SEC_CERT:tlsDir+'server.crt',SEC_KEY:tlsDir+'server.key',
  SEC_POLICY:dir+'/policy.json',SEC_REGISTRY:dir+'/registry.json',SEC_IAM_SECRET:app.verifier_secret,
  SEC_LISTEN:'127.0.0.1:18443',SEC_UPSTREAM_LAB:upstreamKey,SEC_UPSTREAM_EAC:liveEAC?process.env.LAB_EAC_TOKEN:upstreamKey,
  SEC_UPSTREAM_EAC_DPOP_SEED:liveEAC?process.env.LAB_EAC_SEED:randomBytes(32).toString('hex')}
writeFileSync(env.SEC_POLICY,JSON.stringify(mapping))
writeFileSync(env.SEC_REGISTRY,JSON.stringify(routes))
execFileSync(dir+'/guardrails',['migrate'],{env})
const server=spawn(dir+'/guardrails',[],{env,stdio:'inherit'})
try{
  const invoke=()=>invokeProxy(client,tls,{tool_id:'chat',execution_id:randomUUID(),text:'test input'})
  let first
  for(let i=0;i<40;i++){
    try{first=await invoke();break}
    catch(e){if(e.code!=='ECONNREFUSED'||server.exitCode!==null)throw e;await wait(100)}
  }
  assert.equal(first?.output,'accepted')
  await policy(false)
  await assert.rejects(invoke,/Proxy HTTP 403/)
  await policy(true)
  assert.equal((await invoke()).output,'accepted')
  const job={tool_id:'ticket',execution_id:randomUUID(),arguments:{title:'maintenance'}}
  // Optional Octop lab executes each step in a separate Python process.
  const octop=process.env.LAB_OCTOP
  const password=randomBytes(24).toString('hex')
  const identityFile=dir+'/octop.json'
  if(octop)saveIdentity(identityFile,identity,keys,password)
  function step(action,id=''){
    const out=execFileSync(octop+'/.venv/bin/python',['-c',`
import asyncio,sys
from langchain_core.runnables.config import set_config_context
from main import maintenance_ticket
with set_config_context({"configurable":{"agent_id":"lab","user":7,"thread_id":"maintenance-1"}}) as ctx:
    print(ctx.run(asyncio.run,maintenance_ticket(sys.argv[1],sys.argv[2])))
`,action,id],{cwd:octop+'/plugins/governed-operations',encoding:'utf8',env:{
        PATH:process.env.PATH,OPS_AGENT:'lab',OPS_USER:'7',OPS_IDENTITY:identityFile,
        OPS_PASSWORD:password,OPS_SDK:process.cwd()+'/sdk/typescript/src',OPS_DEV:'true',
        OPS_CA:tlsDir+'ca.crt',OPS_CERT:tlsDir+'analyst.crt',OPS_KEY:tlsDir+'analyst.key'}})
    return JSON.parse(out)
  }
  const approval=octop?step('request'):await invokeProxy(client,tls,job)
  if(octop)job.execution_id=approval.execution_id
  assert.equal(approval.decision,'APPROVAL')
  assert.equal(writes,0)
  await new Promise((resolve,reject)=>{
    const req=request(resource.replace('/proxy','/approvals/'+approval.approval_id+'/approve'),{
      method:'POST',ca:tls.ca,cert:readFileSync(tlsDir+'reviewer.crt'),key:readFileSync(tlsDir+'reviewer.key'),
      headers:{'Content-Type':'application/json','X-Security-Request':'1'}},res=>{
        res.resume()
        res.statusCode===200?resolve():reject(Error('Approval HTTP '+res.statusCode))
      })
    req.on('error',reject)
    req.end('{}')
  })
  const lost=octop?step('resume',approval.approval_id):await invokeProxy(client,tls,{...job,approval_id:approval.approval_id})
  assert.equal(lost.business_status,'UNKNOWN')
  if(!liveEAC && !octop)assert.equal(lost.decision_id,savedKey)
  const check=()=>invokeProxy(client,tls,{tool_id:'ticket',execution_id:job.execution_id,operation:'status'})
  assert.equal((octop?step('status'):await check()).business_status,'SUCCESS')
  if(octop){
    assert.equal(lost.execution_id,job.execution_id)
    const browser=await chromium.launch({executablePath:process.env.CHROMIUM})
    try{
      const origin=new URL(resource).origin
      const page=await browser.newPage({ignoreHTTPSErrors:true,clientCertificates:[
        {origin,certPath:tlsDir+'reviewer.crt',keyPath:tlsDir+'reviewer.key'}]})
      await page.goto(origin)
      await page.locator('[data-page=ledger]').click()
      const row=page.locator('#receipts tr').filter({hasText:job.execution_id})
      await row.waitFor()
      assert.match(await row.innerText(),/SUCCESS/)
      await page.selectOption('#filter','open')
      assert.equal(await row.count(),0)
      await page.selectOption('#filter','done')
      assert.equal(await row.count(),1)
      console.log('Octop restart and reviewer console passed')
    }finally{await browser.close()}
  }
  assert.equal(writes,liveEAC?0:1)
  console.log('Approved write and lost receipt recovery passed')
  const revoked=await manage('agents/'+agent.id+'/revoke-credentials','POST')
  assert.equal(revoked.keycloak_sync,'OK')
  await assert.rejects(invoke,/Proxy HTTP 403/)
  await assert.rejects(new AgentClient(identity,keys,true).token(),/Token request failed 40[01]/)
  await assert.rejects(check,/Proxy HTTP 403/)
  assert.equal(calls,2)
  console.log('mTLS, live authorization, revocation and Keycloak client disable passed')
}finally{
  server.kill()
  fixture.close()
}
