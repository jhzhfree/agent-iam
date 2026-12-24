import {test} from 'node:test'
import assert from 'node:assert/strict'
import {AgentClient,generateKeys} from '../src/index.ts'
import {invokeProxy,parseBusinessReceipt} from '../src/proxy.ts'

const keys=generateKeys()
const tls={ca:Buffer.alloc(0),key:Buffer.alloc(0),cert:Buffer.alloc(0)}
const call={execution_mode:'autonomous' as const,tool_id:'chat',execution_id:'fixture',text:'hello'}
const client=(resource:string)=>new AgentClient({
  agent_id:'bot',client_id:'test',issuer:'https://issuer.invalid',resource,scopes:'proxy:llm:chat'
},keys,true)

test('proxy rejects insecure or unrelated audiences before token acquisition',async()=>{
  for(const resource of [
    'http://localhost:18443/api/v1/security/proxy',
    'https://gateway.invalid/api/v1/security/proxy?mode=other',
    'https://gateway.invalid/api/v1/security/proxy/routes'
  ]) await assert.rejects(invokeProxy(client(resource),tls,call),/Invalid proxy audience/)
})
test('proxy bounds encoded bytes before sending secrets',async()=>{
  const c=client('https://gateway.invalid/api/v1/security/proxy')
  await assert.rejects(invokeProxy(c,tls,{...call,text:'测'.repeat(22000)}),/request too large/)
})

test('receipt binds execution, validates status and drops upstream data',()=>{
  const d={decision:'RECEIPT',decision_id:'decision',execution_id:'job',
    invocation_id:'a'.repeat(48),business_status:'SUCCESS'}
  assert.deepEqual(parseBusinessReceipt({...d,secret:'private'},'job'),d)
  for(const patch of [{execution_id:'other'},{business_status:'OK'},{invocation_id:''},{decision:'ALLOW'}])
    assert.throws(()=>parseBusinessReceipt({...d,...patch},'job'),/Invalid business receipt/)
  assert.equal(parseBusinessReceipt({...d,business_status:'UNKNOWN',invocation_id:''},'job').business_status,'UNKNOWN')
})
