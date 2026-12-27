<script setup lang="ts">
import ScopeRemoval from './ScopeRemoval.vue'
import UsageReview from './UsageReview.vue'
import {computed,onMounted,onUnmounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
defineEmits<{inspect:[app:string]}>()
const {t,locale}=useI18n()
type Subject={valid_until?:string,blocked?:string,agent_id:string,agent:string,state:string,enabled:boolean,stamp:string,role_name?:string,role_scopes?:string,eligibility:string,scopes:string,linked:boolean,due_at?:string,reviewer?:string,ticket?:string}
type Route={agent_id?:string,agent?:string,scope:string,target?:string,resource?:string,declared:boolean,required:boolean,policy_enabled:boolean,expected_mode?:string,execution_mode?:string,covered:boolean,finding:string,fleet:string}
const apps=ref<{id:string,name:string,due:number,manual?:number,queued?:number}[]>([]),app=ref('')
type SyncJob={id:string,batch:string,agent:string,agent_id:string,ticket:string,attempts:number,next_attempt?:string}
const report=ref<{completed?:(SyncJob & {completed_at:string})[],sync?:SyncJob[],members:Subject[],routes:Route[],verified:number}>()
const selected=ref<string[]>([]),ticket=ref(''),query=ref(''),busy=ref(false),error=ref(''),result=ref('')
const gaps=ref(false),due=ref(false)
const ending=ref(false),now=ref(Date.now())
const deadline=(m:Subject)=>m.valid_until?Date.parse(m.valid_until):Infinity
const expired=(m:Subject)=>deadline(m)<=now.value
const urgent=(m:Subject)=>m.enabled&&deadline(m)<=now.value+7*86400000
const nextReview=(m:Subject)=>new Date(Math.min(deadline(m),now.value+90*86400000)).toLocaleDateString(locale.value)
const clock=window.setInterval(()=>{now.value=Date.now()},30000)
onUnmounted(()=>clearInterval(clock))
const needs=(m:Subject)=>!!m.blocked||['NEW','CHANGED','DUE'].includes(m.state)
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
 return rows.filter(row=>(!ending.value||(row.member&&urgent(row.member)))&&(!due.value||(row.member&&needs(row.member)))&&
   (!gaps.value||row.routes.some(r=>!r.covered))&&
   [row.name,row.key,row.member?.role_name,row.member?.scopes,...row.routes.flatMap(r=>[r.scope,r.target,r.resource])].join(' ').toLowerCase().includes(query.value.trim().toLowerCase()))
})
type Rule={id:string,first_scope:string,second_scope:string,ticket:string,removal_id?:string,mine:boolean,expired:boolean}
const rules=ref<Rule[]>([]),first=ref(''),second=ref(''),reference=ref('')
const conflicts=computed(()=>report.value?.members.filter(m=>m.blocked)||[])
const choices=computed(()=>Array.from(new Set(report.value?.routes.map(r=>r.scope))).sort())
const canCreate=computed(()=>first.value&&second.value&&first.value!==second.value&&/^[a-zA-Z0-9_.:-]{1,128}$/.test(reference.value))
async function updateRule(action:string,r?:Rule){
 if(busy.value||!confirm(t('sd'+action)+' · '+(r?.first_scope||first.value)+' / '+(r?.second_scope||second.value)+'?'))return
 busy.value=true;error.value='';result.value=''
 try{
  const path='certification/'+app.value+'/separation'
  if(r)await props.api(path+'/'+r.id,'POST',{action,request:action==='REQUEST'?null:r.removal_id})
  else await props.api(path,'POST',{first:first.value,second:second.value,ticket:reference.value})
  result.value=t('sdSaved')
  await load()
 }catch{error.value=t('crError')}
 finally{busy.value=false}
}
const ready=computed(()=>!busy.value&&selected.value.length>0&&/^[a-zA-Z0-9_.:-]{1,128}$/.test(ticket.value))
const batchId=ref('')
const counts=ref<{total:number,completed:number,manual:number,queued:number}>()
const validBatch=computed(()=>/^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(batchId.value))
async function lookup(){
 if(busy.value||!validBatch.value)return
 busy.value=true;error.value='';counts.value=undefined
 try{
  counts.value=await props.api('certification/'+app.value+'/sync/batches/'+batchId.value)
 }catch{error.value=t('crError')}
 finally{busy.value=false}
}
async function load(){
 counts.value=undefined;batchId.value=''

 busy.value=true;error.value='';selected.value=[];report.value=undefined
 try{
  apps.value=await props.api('certification')
  if(!app.value)app.value=apps.value[0]?.id||''
  first.value='';second.value='';reference.value=''
  if(app.value){
   const base='certification/'+app.value
   const [data,policy]=await Promise.all([props.api(base),props.api(base+'/separation')])
   rules.value=policy;report.value=data
  }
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
   <option v-for="a in apps" :key="a.id" :value="a.id">{{a.name}}{{a.manual?' · '+t('crManual')+' '+a.manual:''}}{{a.queued?' · '+t('syncWaiting')+' '+a.queued:''}} · {{t('crDue')}} {{a.due}} · {{a.id}}</option>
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
  <UsageReview :key="app" :app="app" :api="api" :members="report.members"/>
  <ScopeRemoval :key="'cut-'+app" :app="app" :api="api" :members="report.members" :rules="rules" @refresh="load"/>
  <details class="sod" :open="conflicts.length>0">
   <summary>{{t('sdTitle')}} · {{rules.length}}　{{t('sdConflict')}} · {{conflicts.length}}</summary>
   <p>{{t('sdHint')}}</p>
   <div v-for="r in rules" :key="r.id" class="crbar pair">
    <div><b>{{r.first_scope}} ⟷ {{r.second_scope}}</b><small>{{r.ticket}} · {{t(!r.removal_id?'sdActive':r.expired?'sdExpired':'sdPending')}}</small></div>
    <button v-if="!r.removal_id||r.expired" :disabled="busy" @click="updateRule('REQUEST',r)">{{t('sdREQUEST')}}</button>
    <template v-else>
     <button v-if="!r.mine" :disabled="busy" @click="updateRule('APPROVE',r)">{{t('sdAPPROVE')}}</button>
     <button :disabled="busy" @click="updateRule('CANCEL',r)">{{t('sdCANCEL')}}</button>
    </template>
   </div>
   <div class="crbar create">
    <select :aria-label="t('sdA')" v-model="first"><option value="">{{t('sdA')}}</option><option v-for="s in choices" :key="s">{{s}}</option></select>
    <select :aria-label="t('sdB')" v-model="second"><option value="">{{t('sdB')}}</option><option v-for="s in choices" :disabled="s===first" :key="s">{{s}}</option></select>
    <input :aria-label="t('crTicket')" :placeholder="t('crTicket')" maxlength="128" v-model.trim="reference">
    <button :disabled="busy||!canCreate" @click="updateRule('CREATE')">{{t('sdCREATE')}}</button>
   </div>
  </details>
  <form class="batchLookup" @submit.prevent="lookup">
   <input v-model.trim="batchId" :disabled="busy" :placeholder="t('batchId')" :aria-label="t('batchId')" @input="counts=undefined">
   <button :disabled="busy||!validBatch">{{t('batchSearch')}}</button>
   <output v-if="counts">
    <template v-if="counts.total">
     <b>{{t('batchDone')}} {{counts.completed}} / {{counts.total}}</b>
     · {{t('crManual')}} {{counts.manual}} · {{t('syncWaiting')}} {{counts.queued}}
    </template>
    <template v-else>{{t('batchEmpty')}}</template>
   </output>
  </form>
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
  <details v-if="report.completed?.length" class="synced">
   <summary>{{t('syncHistory')}} · {{report.completed.length}}</summary>
   <div v-for="job in report.completed" :key="job.id">
    <b>{{job.agent}} · {{job.ticket}}</b>
    <small>{{new Date(job.completed_at).toLocaleString(locale)}} · {{t('crAttempts')}} {{job.attempts}}</small>
    <small>{{job.agent_id}} · {{job.batch}}</small>
   </div>
  </details>
  <p>{{t('crHint')}}</p>
  <div class="crbar" @input="selected=[]">
   <input type="search" :placeholder="t('crSearch')" :aria-label="t('crSearch')" v-model="query">
   <label><input type="checkbox" v-model="due">{{t('crDue')}}</label>
   <label><input type="checkbox" v-model="ending">{{t('leaseSoon')}}</label>
  <label><input type="checkbox" v-model="gaps">{{t('crGaps')}}</label>
  </div>
  <div class="crbar actions">
   <b>{{t('crPicked')}} {{selected.length}} / 50</b>
   <input v-model.trim="ticket" maxlength="128" :placeholder="t('crTicket')" :aria-label="t('crTicket')">
   <button :disabled="!ready||report.members.some(m=>selected.includes(m.agent_id)&&(m.blocked||expired(m)))" @click="decide('RETAIN')">{{t('crKeep')}}</button>
   <button class="danger" :disabled="!ready" @click="decide('REVOKE')">{{t('crRevoke')}}</button>
  </div>
  <p v-if="!groups.length">{{t('crEmpty')}}</p>
  <article v-for="row in groups" :key="row.key">
   <div class="crbar">
    <label><input v-if="row.member?.enabled" type="checkbox" v-model="selected" :value="row.key"
      :disabled="busy||(!selected.includes(row.key)&&selected.length>=50)">{{row.name}}</label>
    <b v-if="row.member" :class="{warn:needs(row.member)}">{{row.member.blocked?t('sdConflict'):t('cr'+row.member.state)}}</b>
    <small>{{row.key}}</small>
   </div>
   <template v-if="row.member">
    <p>{{row.member.role_name||t('crDirect')}} · {{row.member.eligibility}} · {{row.member.linked?t('crLinked'):t('crUnlinked')}}</p>
    <p class="blocked" v-if="row.member.blocked">{{t('sdBlocked')}} · {{row.member.blocked}}</p>
    <small>{{t('crScopes')}} · {{row.member.scopes}}</small>
    <small v-if="row.member.role_scopes">{{t('crCeiling')}} · {{row.member.role_scopes}}</small>
    <p class="lease" v-if="row.member.enabled" :class="{warn:urgent(row.member)}">
     <b>{{t(expired(row.member)?'lpEXPIRED':urgent(row.member)?'lpEXPIRING':row.member.valid_until?'lpACTIVE':'lpUNBOUNDED')}}</b>
     {{row.member.valid_until?new Date(row.member.valid_until).toLocaleString(locale):''}}
     · {{expired(row.member)?t('leaseRenew'):t('leaseReview',{date:nextReview(row.member)})}}
    </p>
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
.lease{background:#edf6f6;padding:12px;border-radius:10px}.lease.warn{background:#fff3db;color:#84400a}
.sod{background:#f2f6ff;border:1px solid #c7d5ed;padding:16px;border-radius:14px;margin:12px 0}
.sod summary{font-weight:700;cursor:pointer;color:#24466d}
.pair{border-top:1px solid #c7d5ed;padding-top:12px}
.pair div{flex:1 1 270px;min-width:0}
.blocked{background:#fff1e1;color:#963a0b;padding:10px;border-radius:8px}
.create select{flex:1 1 180px}
@media(max-width:720px){.create select{flex-basis:100%}}
.batchLookup{display:flex;flex-wrap:wrap;gap:10px;align-items:center;margin:16px 0}
.batchLookup input{flex:1 1 340px;min-width:0}
.batchLookup output{flex-basis:100%;padding:12px;border-radius:10px;background:#eef4ff;color:#22457a}
.synced{background:#eefaf5;border:1px solid #b6dfce;border-radius:14px;padding:16px;color:#145741;overflow-wrap:anywhere}
.synced summary{cursor:pointer;font-weight:600}
.synced div{border-top:1px solid #c8e6da;margin-top:12px;padding-top:12px}
.synced small{display:block}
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
