export type Review={id:string,name:string,agent_id:string,reference:string|null,status:string,mine:boolean,requested_by:string,reviewed_by:string|null,created_at:string,expires_at:string,reviewed_at:string|null,keycloak_sync:string|null,gateway_receipt:string|null}
export const matches=(r:Review,key:string)=>key==='all'||(key==='issues'
 ?r.status==='REVOKED'&&(!r.keycloak_sync||r.keycloak_sync==='FAILED'||r.gateway_receipt==='PENDING')
 :r.status==='PENDING'&&r.mine===(key==='mine'))
