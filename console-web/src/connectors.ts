// Parse only the subset expressible by the gateway's fixed argument allowlist.
export type Entry={auth:string,name:string,path:string,args:Record<string,string[]>}
export type Catalog={kind:'api'|'mcp',items:Entry[],skipped:number}
const object=(x:any)=>x!==null&&typeof x==='object'&&!Array.isArray(x)
function fields(schema:any){
 if(!object(schema)||schema.type!=='object'||!object(schema.properties??{})||
  Object.keys(schema).some(k=>!['type','properties','required','additionalProperties','description','title'].includes(k))||
  (schema.additionalProperties!==undefined&&schema.additionalProperties!==false))return null
 const props=schema.properties??{}, keys=Object.keys(props).sort(),required=schema.required??[]
 if(!Array.isArray(required)||required.length!==keys.length||keys.some(k=>!required.includes(k)))return null
 const args:Record<string,string[]>=Object.create(null)
 for(const k of keys){
  const v=props[k]
  if(!/^[a-zA-Z][a-zA-Z0-9_-]{0,63}$/.test(k)||/password|token|secret|api[_-]?key|credential|authorization/i.test(k)||
   !object(v)||Object.keys(v).some(f=>!['type','enum','description','title'].includes(f))||
   v.type!=='string'||!Array.isArray(v.enum)||!v.enum.length||
   v.enum.some((x:any)=>typeof x!=='string'||!x.trim()||x.length>256))return null
  args[k]=[...new Set<string>(v.enum)].sort()
 }
 return JSON.stringify(args).length<=8192?args:null
}
function authentication(doc:any,op:any){
 const list=op.security??doc.security
 if(list===undefined)return 'bearer'
 if(!Array.isArray(list))return ''
 for(const rule of list){
  if(!object(rule)||Object.keys(rule).length!==1)continue
  const key=Object.keys(rule)[0],scheme=doc.components?.securitySchemes?.[key]
  if(!Array.isArray(rule[key])||rule[key].length)continue
  if(scheme?.type==='http'&&scheme.scheme?.toLowerCase()==='bearer')return 'bearer'
  if(scheme?.type==='apiKey'&&scheme.in==='header'&&scheme.name?.toLowerCase()==='x-api-key')return 'api_key'
  if(scheme?.type==='oauth2'&&object(scheme.flows?.clientCredentials))return 'oauth2'
 }
 return ''
}
export function parseCatalog(doc:any):Catalog{
 const items:Entry[]=[],names=new Set<string>()
 let skipped=0
 function add(name:any,path:string,schema:any,auth='bearer'){
  const args=fields(schema)
  if(typeof name!=='string'||! /^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}$/.test(name)||!args){skipped++;return}
  if(names.has(name)||items.length>=500)throw Error()
  names.add(name);items.push({name,path,args,auth})
 }
 if(/^3\.[01]\.\d+$/.test(doc?.openapi)&&object(doc.paths)){
  for(const [path,p] of Object.entries<any>(doc.paths)){
   if(!object(p))throw Error()
   for(const method of Object.keys(p).filter(k=>/^(get|post|put|patch|delete|head|options|trace)$/.test(k))){
    const op=p[method],auth=object(op)?authentication(doc,op):''
    if(method!=='post'||!object(op)||!/^(\/[a-zA-Z0-9_-][a-zA-Z0-9_.-]*)+$/.test(path)||
       p.$ref||op.$ref||p.parameters?.length||op.parameters?.length||!auth){skipped++;continue}
    add(op.operationId,path,op.requestBody?.content?.['application/json']?.schema,auth)
   }
  }
  return {kind:'api',items,skipped}
 }
 const result=doc?.result??doc
 if(!Array.isArray(result?.tools)||result.nextCursor||doc.error)throw Error()
 for(const tool of result.tools)add(tool?.name,'',tool?.inputSchema)
 return {kind:'mcp',items,skipped}
}
export function destination(base:string,path:string){
 if(!/^https:\/\/[^/]/i.test(base)||/[?#\\\s@{}]/.test(base)||/(^|\/)\.{1,2}(\/|$)/.test(base))return ''
 try{
  const u=new URL(base)
  if(!u.hostname||u.username||u.password||u.pathname.includes('%'))return ''
  return path?base.replace(/\/$/,'')+path:base
 }catch{return ''}
}
