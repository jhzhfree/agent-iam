<script setup lang="ts">
import {computed,onMounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
defineEmits<{inspect:[app:string]}>()
const {t,locale}=useI18n()
type Subject={agent_id:string,agent:string,state:string,enabled:boolean,stamp:string,role_name?:string,role_scopes?:string,eligibility:string,scopes:string,linked:boolean,due_at?:string,reviewer?:string,ticket?:string}
type Route={agent_id?:string,agent?:string,scope:string,target?:string,resource?:string,declared:boolean,required:boolean,policy_enabled:boolean,expected_mode?:string,execution_mode?:string,covered:boolean,finding:string,fleet:string}
const apps=ref<{id:string,name:string,due:number}[]>([]),app=ref('')
type SyncJob={id:string,batch:string,agent:string,agent_id:string,ticket:string,attempts:number,next_attempt?:string}
const report=ref<{sync?:SyncJob[],members:Subject[],routes:Route[],verified:number}>()
const selected=ref<string[]>([]),ticket=ref(''),query=ref(''),busy=ref(false),error=ref(''),result=ref('')
const gaps=ref(false),due=ref(false)
const needs=(m:Subject)=>['NEW','CHANGED','DUE'].includes(m.state)
const groups=computed(()=>{
 const byAgent=new Map<string,Route[]>()
 for(const r of report.value?.routes||[]){
  const key=r.agent_id||''
  if(!byAgent.has(key))byAgent.set(key,[])
  byAgent.get(key)!.push(r)
 }
 const rows=(report.value?.members||[]).map(m=>{
  const routes=byAgent.get(m.agent_id)||[]
  byAgent.delete(m.agent_id)
  return {key:m.agent_id,name:m.agent,member:m as Subject|undefined,routes}
 })
 for(const [key,routes] of byAgent)rows.push({key,name:routes[0].agent||t('crUnassigned'),member:undefined,routes})
 return rows.filter(row=>(!due.value||(row.member&&needs(row.member)))&&
   (!gaps.value||row.routes.some(r=>!r.covered))&&
   [row.name,row.key,row.member?.role_name,row.member?.scopes,...row.routes.flatMap(r=>[r.scope,r.target,r.resource])].join(' ').toLowerCase().includes(query.value.trim().toLowerCase()))
})
const ready=computed(()=>!busy.value&&selected.value.length>0&&/^[a-zA-Z0-9_.:-]{1,128}$/.test(ticket.value))
async function load(){
 busy.value=true;error.value='';selected.value=[];report.value=undefined
 try{
  apps.value=await props.api('certification')
  if(!app.value)app.value=apps.value[0]?.id||''
  if(app.value)report.value=await props.api('certification/'+app.value)
 }catch{error.value=t('crError')}
 finally{busy.value=false}
}
onMounted(load)
defineExpose({load})
async function retry(job:SyncJob){
 if(busy.value||job.next_attempt||!confirm(t('crRetry')+' · '+job.agent+' · '+job.ticket+'?'))return
 busy.value=true;error.value='';result.value=''
 try{
  await props.api('certification/'+app.value+'/sync/'+job.id+'/retry','POST')
  result.value=t('crQueued')+' · '+job.ticket
  await load()
 }catch{error.value=t('crError')}
 finally{busy.value=false}
}
async function decide(action:string){
 if(!ready.value||!report.value)return
 const items=report.value.members.filter(m=>selected.value.includes(m.agent_id)).map(m=>({agent:m.agent_id,stamp:m.stamp}))
 if(!confirm(t(action==='REVOKE'?'crWarn':'crConfirm')+' · '+items.length))return
 busy.value=true;result.value='';error.value=''
 try{
  const reply=await props.api('certification/'+app.value,'POST',{ticket:ticket.value,items,action})
  result.value=t('crDone')+' · '+reply.count+' · '+reply.batch+(reply.sync_failed?' · '+t('crSync')+' '+reply.sync_failed:'')
  ticket.value=''
  await load()
 }catch{error.value=t('crError');selected.value=[];report.value=undefined}
 finally{busy.value=false}
}
</script>
<template>
<section id="certification">
 <div class="crbar">
  <select :aria-label="t('crApp')" v-model="app" :disabled="busy" @change="result='';ticket='';load()">
   <option v-for="a in apps" :key="a.id" :value="a.id">{{a.name}} · {{t('crDue')}} {{a.due}} · {{a.id}}</option>
  </select>
  <button :disabled="busy" @click="load">{{t('crScan')}}</button>
  <button v-if="app" @click="$emit('inspect',app)">{{t('crManage')}}</button>
 </div>
 <p role="alert" v-if="error">{{error}}</p><p role="status" v-if="result">{{result}}</p>
 <p v-if="!busy&&!apps.length&&!error">{{t('crEmpty')}}</p>
 <template v-if="report">
  <div class="crmetrics"><div><b>{{report.members.filter(needs).length}}</b>{{t('crDue')}}</div>
   <div><b>{{report.verified}} / {{report.routes.length}}</b>{{t('crCoverage')}}</div>
   <div><b>{{report.routes.length-report.verified}}</b>{{t('crGaps')}}</div>
  </div>
  <section v-if="report.sync?.length" class="sync">
   <b>{{t('crPending')}} · {{report.sync.length}}</b>
   <p>{{t('crLocal')}}</p>
   <div class="crbar" v-for="job in report.sync" :key="job.id">
    <div><b>{{job.agent}} · {{job.ticket}}</b>
     <small>{{job.agent_id}} · {{job.batch}}</small>
     <small>{{t('crAttempts')}} {{job.attempts}} · {{job.next_attempt?t('crSchedule')+' '+new Date(job.next_attempt).toLocaleString(locale):t('crManual')}}</small>
    </div>
    <button v-if="!job.next_attempt" :disabled="busy" @click="retry(job)">{{t('crRetry')}}</button>
   </div>
  </section>
  <p>{{t('crHint')}}</p>
  <div class="crbar" @input="selected=[]">
   <input type="search" :placeholder="t('crSearch')" :aria-label="t('crSearch')" v-model="query">
   <label><input type="checkbox" v-model="due">{{t('crDue')}}</label>
   <label><input type="checkbox" v-model="gaps">{{t('crGaps')}}</label>
  </div>
  <div class="crbar actions">
   <b>{{t('crPicked')}} {{selected.length}} / 50</b>
   <input v-model.trim="ticket" maxlength="128" :placeholder="t('crTicket')" :aria-label="t('crTicket')">
   <button :disabled="!ready" @click="decide('RETAIN')">{{t('crKeep')}}</button>
   <button class="danger" :disabled="!ready" @click="decide('REVOKE')">{{t('crRevoke')}}</button>
  </div>
  <p v-if="!groups.length">{{t('crEmpty')}}</p>
  <article v-for="row in groups" :key="row.key">
   <div class="crbar">
    <label><input v-if="row.member?.enabled" type="checkbox" v-model="selected" :value="row.key"
      :disabled="busy||(!selected.includes(row.key)&&selected.length>=50)">{{row.name}}</label>
    <b v-if="row.member" :class="{warn:needs(row.member)}">{{t('cr'+row.member.state)}}</b>
    <small>{{row.key}}</small>
   </div>
   <template v-if="row.member">
    <p>{{row.member.role_name||t('crDirect')}} · {{row.member.eligibility}} · {{row.member.linked?t('crLinked'):t('crUnlinked')}}</p>
    <small>{{t('crScopes')}} · {{row.member.scopes}}</small>
    <small v-if="row.member.role_scopes">{{t('crCeiling')}} · {{row.member.role_scopes}}</small>
    <small v-if="row.member.due_at">{{t('crNext')}} · {{new Date(row.member.due_at).toLocaleDateString(locale)}} · {{row.member.ticket}} · {{row.member.reviewer}}</small>
   </template>
   <div class="route" v-for="route in row.routes" :key="route.scope">
    <div><b>{{route.scope}}</b><small>{{[route.resource,route.target].filter(Boolean).join(' → ')}}</small></div>
    <div>{{route.expected_mode||route.execution_mode||'—'}}<small>{{t('crPolicy')}} · {{route.policy_enabled?'ON':'OFF'}} · {{route.declared?t('crDeclared'):t('crMissing')}}</small></div>
    <div :class="{warn:!route.covered}">{{route.finding}}<small>{{t('crNodes')}} · {{route.fleet}}</small></div>
   </div>
  </article>
 </template>
</section>
</template>
<style scoped>
.sync{background:#fff8ee;border:1px solid #edc997;border-radius:14px;padding:16px;color:#844412}
.sync .crbar{border-top:1px solid #eddbbc;padding-top:12px;justify-content:space-between;margin-bottom:0}
.sync .crbar div{min-width:0}
.sync button{background:#884511;color:white}
#certification{color:#18374a;overflow-wrap:anywhere}
.crbar,.crmetrics{display:flex;flex-wrap:wrap;gap:12px;align-items:center;margin:14px 0}
.crmetrics{background:linear-gradient(115deg,#10354b,#10675e);color:white;border-radius:16px;padding:22px}
.crmetrics div{flex:1;min-width:100px;font-size:13px}.crmetrics b{font-size:26px;display:block;color:#8af1d1}
.crbar input:not([type=checkbox]),select{flex:1;min-width:0;max-width:100%}
input[type=checkbox]{width:17px;height:17px;accent-color:#067769;margin-right:7px}
label{display:flex;flex-direction:row;min-width:0;flex:0 1 auto;align-items:center;font-weight:650}
article,.actions{border:1px solid #cee0e5;padding:14px 18px;border-radius:14px;background:#fff;margin:12px 0}
.actions{background:#eef8f6}.danger{color:#a7213f;border:1px solid #e5a3ae}
small,p{color:#496577;line-height:1.65}small{display:block}
.route{display:grid;grid-template-columns:1.3fr 1.2fr 1fr;gap:10px;padding:12px 0;border-top:1px solid #deeaed;margin-top:10px;color:#00705d}
.warn,[role=alert]{color:#9e4207}
@media(max-width:720px){.route{grid-template-columns:1fr}.crbar input:not([type=checkbox]),select{flex-basis:100%}.crbar>*{min-width:0}.crmetrics{padding:14px}}
</style>
