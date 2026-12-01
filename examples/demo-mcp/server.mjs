// Local demonstration resource; a trusted verifier client calls the control plane.
// No real asset access or shell execution. Stateless JSON-only Streamable HTTP example.
import http from 'node:http';
const required=k=>{const v=process.env[k];if(!v)throw Error('Missing '+k);return v};
const app=required('APP_ID'), secret=required('APP_SECRET'), control=required('CONTROL_BASE'), resource=required('RESOURCE_URL');
const uri=new URL(resource);if(uri.hostname!=='localhost'&&uri.hostname!=='127.0.0.1')throw Error('Demo must be loopback');
const userAssets=JSON.parse(process.env.LOCAL_USER_ASSETS||'{"ops":["server-001"],"audit":["server-002"]}');
const tools=[{name:'query_asset',description:'Read an assigned demo asset',inputSchema:{type:'object',properties:{asset_id:{type:'string'}},required:['asset_id'],additionalProperties:false}}];
function reply(res,status,data,headers={}){res.writeHead(status,{'Content-Type':'application/json','Cache-Control':'no-store',...headers});res.end(data===undefined?undefined:JSON.stringify(data))}
const metadataPath='/.well-known/oauth-protected-resource'+uri.pathname;
const server=http.createServer(async(req,res)=>{try{
 if(req.headers.origin){reply(res,403,{error:'origin_not_allowed'});return}
 if(req.url===metadataPath&&req.method==='GET'){reply(res,200,{resource,authorization_servers:[required('AGENT_ISSUER')],scopes_supported:['bastion:asset:read'],dpop_signing_alg_values_supported:['ES256']});return}
 if(req.url!==uri.pathname||req.method!=='POST'){reply(res,405,{error:'method_not_allowed'});return}
 const countHeader=name=>req.rawHeaders.filter((x,i)=>i%2===0&&x.toLowerCase()===name).length;if(countHeader('authorization')!==1||countHeader('dpop')>1){reply(res,401,{error:'invalid_token'});return}const auth=req.headers.authorization||'';const [scheme,token,...extra]=auth.split(' ');if(!token||extra.length||!['Bearer','DPoP'].includes(scheme)){reply(res,401,{error:'invalid_token'},{'WWW-Authenticate':`Bearer resource_metadata="${uri.origin}${metadataPath}"`});return}
 const verification=await fetch(control+'/api/v1/verify',{method:'POST',headers:{'content-type':'application/json','X-App-Id':app,'X-App-Secret':secret},body:JSON.stringify({scheme,token,proof:req.headers.dpop||'',method:'POST',uri:resource}),signal:AbortSignal.timeout(5000),redirect:'error'});
 if(!verification.ok){reply(res,401,{error:'invalid_token'});return}const p=await verification.json();if(!p.active||!Object.hasOwn(userAssets,p.local_subject)){reply(res,403,{error:'local_user_denied'});return}
 let data='';for await(const chunk of req){data+=chunk;if(data.length>65536){reply(res,413,{error:'too_large'});return}}
 const m=JSON.parse(data);const result=value=>reply(res,200,{jsonrpc:'2.0',id:m.id,result:value});const error=(code,message)=>reply(res,200,{jsonrpc:'2.0',id:m.id??null,error:{code,message}});
 if(m.jsonrpc!=='2.0'){error(-32600,'Invalid Request');return}
 if(m.method==='initialize'){result({protocolVersion:'2025-11-25',capabilities:{tools:{}},serverInfo:{name:'agentiam-demo',version:'0.1.0'}});return}
 if(m.method==='notifications/initialized'){reply(res,202);return}
 const canRead=p.scopes.includes('bastion:asset:read');if(m.method==='tools/list'){result({tools:canRead?tools:[]});return}
 if(m.method==='tools/call'){const id=m.params?.arguments?.asset_id;if(m.params?.name!=='query_asset'||!canRead||!userAssets[p.local_subject].includes(id)){result({isError:true,content:[{type:'text',text:'Access denied'}]});return}result({content:[{type:'text',text:JSON.stringify({asset_id:id,name:'Demo asset',local_subject:p.local_subject})}]});return}
 error(-32601,'Method not found');
 }catch{if(!res.headersSent)reply(res,503,{error:'request_failed'});else res.end()}});server.listen(Number(uri.port||8090),'127.0.0.1',()=>console.log('Demo MCP listening on '+resource));
