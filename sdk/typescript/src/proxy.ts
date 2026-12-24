import {request} from 'node:https'
import {AgentClient, proof} from './index.ts'

export type ProxyCertificate = { cert: Buffer; key: Buffer; ca: Buffer }
export type Invocation = {
  execution_mode: "autonomous" | "on_behalf_of"
  tool_id: string
  execution_id: string
} & (
  | {operation:'status'; approval_id?:never; text?:never; arguments?:never}
  | {operation?:never; approval_id?:string; text:string; arguments?:never}
  | {operation?:never; approval_id?:string; text?:never; arguments:Record<string,string>}
)

const statuses = ['UNKNOWN','PENDING_APPROVAL','QUEUED','LEASED','DISPATCHING','RUNNING',
  'SUCCESS','FAILED','DENIED','REJECTED','CANCELLED','EXPIRED'] as const

export type BusinessReceipt = {
  decision:'RECEIPT'
  decision_id:string
  execution_id:string
  invocation_id:string
  business_status:typeof statuses[number]
}

export function parseBusinessReceipt(value:unknown, execution:string):BusinessReceipt {
  const d=value as Partial<BusinessReceipt> | null
  if(d?.decision!=='RECEIPT' || !execution || d.execution_id!==execution ||
    typeof d.decision_id!=='string' || !d.decision_id || !d.business_status ||
    !statuses.includes(d.business_status) || typeof d.invocation_id!=='string' ||
    (!/^[a-f0-9]{48}$/.test(d.invocation_id) && !(d.business_status==='UNKNOWN' && d.invocation_id==='')))
    throw Error('Invalid business receipt')
  return {decision:'RECEIPT',decision_id:d.decision_id,execution_id:execution,
    invocation_id:d.invocation_id,business_status:d.business_status}
}

export type ProxyDecision =
  | BusinessReceipt
  | {decision:'ALLOW'; decision_id:string; output:string}
  | {decision:'BLOCK'; decision_id:string; reason:string}
  | {decision:'APPROVAL'; decision_id:string; approval_id:string}

// One invocation, no redirects or automatic retries. After transport failure
// reconcile the original execution_id with the executor before a new call.
export async function invokeProxy(client:AgentClient, tls:ProxyCertificate, call:Invocation):Promise<ProxyDecision> {
  const url = new URL(client.identity.resource)
  if(url.protocol!=='https:' || url.username || url.password || url.search || url.hash ||
    url.pathname!=='/api/v1/security/proxy') throw Error('Invalid proxy audience')
  if(!["autonomous","on_behalf_of"].includes(call.execution_mode)) throw Error("Invalid execution mode")
  const body=Buffer.from(JSON.stringify(call))
  if(body.length>65536) throw Error('Proxy request too large')
  const token=await client.token()
  const dpop=proof(client.keys.dpop,'POST',url.href,token)
  return new Promise((resolve,reject)=>{
    const req=request(url,{
      method:'POST',agent:false,cert:tls.cert,key:tls.key,ca:tls.ca,
      minVersion:'TLSv1.3',rejectUnauthorized:true,signal:AbortSignal.timeout(40000),
      headers:{'Content-Type':'application/json','Content-Length':body.length,
        'X-Security-Request':'1',Authorization:'DPoP '+token,DPoP:dpop}
    },res=>{
      if(res.statusCode!==200){
        res.destroy()
        reject(Error('Proxy HTTP '+res.statusCode))
        return
      }
      const chunks:Buffer[]=[]
      let size=0
      res.on('error',reject)
      res.on('data',(chunk:Buffer)=>{
        size+=chunk.length
        if(size>8*1024*1024) res.destroy(Error('Proxy response too large'))
        else chunks.push(chunk)
      })
      res.on('end',()=>{
        try{
          const d=JSON.parse(Buffer.concat(chunks).toString('utf8'))
          if(d.decision==='RECEIPT' || call.operation==='status') return resolve(parseBusinessReceipt(d,call.execution_id))
          if(typeof d.decision_id==='string' && d.decision_id){
            const decision_id=d.decision_id
            if(d.decision==='ALLOW' && typeof d.output==='string')return resolve({decision:'ALLOW',decision_id,output:d.output})
            if(d.decision==='BLOCK' && typeof d.reason==='string')return resolve({decision:'BLOCK',decision_id,reason:d.reason})
            if(d.decision==='APPROVAL' && typeof d.approval_id==='string' && d.approval_id)return resolve({decision:'APPROVAL',decision_id,approval_id:d.approval_id})
          }
        }catch{/* Do not expose malformed response contents. */}
        reject(Error('Invalid proxy decision'))
      })
    })
    req.on('error',reject)
    req.end(body)
  })
}
