import assert from 'node:assert/strict'
import {readFileSync,writeFileSync,existsSync} from 'node:fs'
import {randomUUID,randomBytes} from 'node:crypto'
import {login} from './lab-login.mjs'
import {AgentClient,enroll,generateKeys,proof} from '../sdk/typescript/src/index.ts'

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
await manage('agents/'+agent.id+'/bindings/'+app.id,'PUT',{local_subject:'analyst',scopes:scope})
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
const upstreamKey=randomBytes(24).toString('base64url')
let calls=0
const fixture=createServer(async(req,res)=>{
  assert.equal(req.headers.authorization==='Bearer '+upstreamKey,true)
  assert.ok(!req.headers.dpop && !req.headers['x-app-secret'])
  let raw=''
  for await (const part of req) raw+=part
  assert.equal(JSON.parse(raw).model,'fixture')
  calls++
  res.setHeader('content-type','application/json')
  res.end(JSON.stringify({choices:[{message:{content:'accepted'}}]}))
})
fixture.listen(0,'127.0.0.1')
await once(fixture,'listening')
routes.routes[0].endpoint='http://127.0.0.1:'+fixture.address().port+'/llm'
const tlsDir=dir+'/tls/'
const tls={ca:readFileSync(tlsDir+'ca.crt'),cert:readFileSync(tlsDir+'analyst.crt'),key:readFileSync(tlsDir+'analyst.key')}
const env={PATH:process.env.PATH,AIGW_DATABASE_URL:process.env.AIGW_DATABASE_URL,
  SEC_CLIENT_CA:tlsDir+'ca.crt',SEC_CERT:tlsDir+'server.crt',SEC_KEY:tlsDir+'server.key',
  SEC_POLICY:dir+'/policy.json',SEC_REGISTRY:dir+'/registry.json',SEC_IAM_SECRET:app.verifier_secret,
  SEC_LISTEN:'127.0.0.1:18443',SEC_UPSTREAM_LAB:upstreamKey}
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
  const revoked=await manage('agents/'+agent.id+'/revoke-credentials','POST')
  assert.equal(revoked.keycloak_sync,'OK')
  await assert.rejects(invoke,/Proxy HTTP 403/)
  await assert.rejects(new AgentClient(identity,keys,true).token(),/Token request failed 40[01]/)
  assert.equal(calls,2)
  console.log('mTLS, live authorization, revocation and Keycloak client disable passed')
}finally{
  server.kill()
  fixture.close()
}
