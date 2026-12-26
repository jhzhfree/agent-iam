// Run with Node 24 and the gateway Go toolchain on PATH.
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {execFileSync} from 'node:child_process'
import {parseCatalog,destination} from '../console-web/src/connectors.ts'
const cwd=process.env.GATEWAY_DIR||new URL('../../ai-governance-gateway/',import.meta.url)
const read=name=>JSON.parse(readFileSync(new URL('deploy/security/'+name+'.example.json',typeof cwd==='string'?'file://'+cwd+'/':cwd)))
const manifest=read('business-tools')
manifest.operations=['catalog-openapi','catalog-mcp'].map((name,index)=>{
 const catalog=parseCatalog(read(name))
 assert.equal(catalog.skipped,0)
 const item=catalog.items[0],alias=index?'search':'orders'
 return {kind:catalog.kind,alias,execution_mode:index?'autonomous':'on_behalf_of',
  auth:item.auth,target:item.name,endpoint:destination(index?'https://erp.example.org/mcp':'https://erp.example.org/agent',item.path),
  action:'read',version:'1',resource:alias,sensitive:true,arguments:item.args}
})
const bundle=JSON.parse(execFileSync('go',['run','./cmd/register-tools'],{cwd,input:JSON.stringify(manifest)}))
assert.deepEqual(bundle.iam_scopes,['proxy:api:orders','proxy:mcp:search'])
assert.equal(bundle.registry.routes[0].endpoint,'https://erp.example.org/agent/orders/summary')
assert.equal(bundle.registry.routes[1].target,'orders.search')
assert.ok(bundle.registry.routes.every(r=>r.mandatory))
assert.deepEqual(bundle.OPS_BUSINESS_ROUTES,{orders:'on_behalf_of',search:'autonomous'})
console.log('Both example catalogs passed Go registration checks')
