import {readFileSync} from 'node:fs';
import {createInterface} from 'node:readline';
import {generateKeys,enroll,saveIdentity,loadIdentity,AgentClient,ApiKeyClient} from './index.ts';
const env=process.env;const dev=env.DEV_HTTP==='true';
function required(k:string){const v=env[k];if(!v)throw Error('Missing '+k);return v}
async function main(){const cmd=process.argv[2];if(cmd==='enroll'){const keys=generateKeys();const identity=await enroll(required('CONTROL_BASE'),readFileSync(required('ENROLLMENT_CODE_FILE'),'utf8').trim(),keys,required('AGENT_ISSUER'),dev);saveIdentity(required('IDENTITY_FILE'),identity,keys,required('KEYSTORE_PASSWORD'));console.log(JSON.stringify({agent_id:identity.agent_id,client_id:identity.client_id,resource:identity.resource}));return}
 const client=env.AGENT_API_KEY?new ApiKeyClient(required('RESOURCE_URL'),env.AGENT_API_KEY,dev):(()=>{const x=loadIdentity(required('IDENTITY_FILE'),required('KEYSTORE_PASSWORD'));return new AgentClient(x.identity,x.keys,dev)})();
 const headers={'Accept':'application/json, text/event-stream','MCP-Protocol-Version':'2025-11-25'};
 async function send(message:unknown){const r=await client.send('POST',message,headers);if(!r.ok)throw Error('MCP HTTP '+r.status);if(r.status===202)return null;return r.json()}
 if(cmd==='mcp-proxy'){const lines=createInterface({input:process.stdin,crlfDelay:Infinity});for await(const line of lines){let message:any;try{message=JSON.parse(line);const response=await send(message);if(response!==null&&message.id!==undefined)console.log(JSON.stringify(response))}catch{if(message?.id!==undefined)console.log(JSON.stringify({jsonrpc:'2.0',id:message.id,error:{code:-32000,message:'Upstream request failed'}}));else console.error('Upstream notification failed')}}return}
 if(cmd==='list'||cmd==='call'){await send({jsonrpc:'2.0',id:1,method:'initialize',params:{protocolVersion:'2025-11-25',capabilities:{},clientInfo:{name:'agent-auth',version:'0.1.0'}}});await send({jsonrpc:'2.0',method:'notifications/initialized'});console.log(JSON.stringify(await send(cmd==='list'?{jsonrpc:'2.0',id:2,method:'tools/list'}:{jsonrpc:'2.0',id:2,method:'tools/call',params:{name:process.argv[3],arguments:JSON.parse(process.argv[4]||'{}')}}),null,2));return}
 throw Error('Commands: enroll | list | call <tool> <json> | mcp-proxy');}
main().catch(e=>{console.error(e instanceof Error?e.message:'Failed');process.exitCode=1});
