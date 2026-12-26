import assert from 'node:assert/strict'
import {parseCatalog,destination} from '../console-web/src/connectors.ts'
const schema={type:'object',required:['state'],properties:{state:{type:'string',enum:['open','new']}}}
const tool={name:'list_orders',inputSchema:schema}
assert.deepEqual(parseCatalog({result:{tools:[tool]}}).items[0].args.state,['new','open'])
assert.throws(()=>parseCatalog({tools:[tool,tool]}))
assert.throws(()=>parseCatalog({tools:[tool],nextCursor:'next'}))
assert.throws(()=>parseCatalog({openapi:'2.0',paths:{}}))
for(const bad of [{...schema,required:[]},{...schema,oneOf:[]},{type:'array'},
 {type:'object',properties:{token:schema.properties.state},required:['token']}])
 assert.equal(parseCatalog({tools:[{...tool,inputSchema:bad}]}).skipped,1)
const post={operationId:'orders',requestBody:{content:{'application/json':{schema}}}}
const spec={openapi:'3.1.0',paths:{'/orders':{post,get:{}},'/orders/{id}':{post}}}
assert.equal(parseCatalog(spec).skipped,2)
assert.equal(parseCatalog(spec).items[0].path,'/orders')
assert.equal(parseCatalog({...spec,security:[{key:[]}]}).items.length,0)
assert.equal(parseCatalog({...spec,security:[{key:[]}],components:{securitySchemes:{key:{type:'http',scheme:'bearer'}}}}).items.length,1)
assert.equal(destination('https://erp.example.org/v1/','/orders'),'https://erp.example.org/v1/orders')
for(const base of ['http://example.org','https://key@example.org','https://example.org?token=x','https://example.org/../v1'])
 assert.equal(destination(base,'/orders'),'')
console.log('OpenAPI, MCP, auth, argument and endpoint checks passed')
for(const [scheme,expected] of [
 [{type:'apiKey',in:'header',name:'X-API-Key'},'api_key'],
 [{type:'oauth2',flows:{clientCredentials:{tokenUrl:'https://example.org/token',scopes:{}}}},'oauth2']
]){
 const doc={...spec,security:[{key:[]}],components:{securitySchemes:{key:scheme}}}
 assert.equal(parseCatalog(doc).items[0].auth,expected)
 doc.security=[{key:['admin']}]
 assert.equal(parseCatalog(doc).items.length,0)
}
