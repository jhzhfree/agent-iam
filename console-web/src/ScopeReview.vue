<script setup lang="ts">
import {computed,ref,onBeforeUnmount} from 'vue'
import {boundaryIssues} from './scopeBoundary'
import {useI18n} from 'vue-i18n'
type Row={agent:string;scope:string;execution_mode:string|null;route_hash:string|null;required:boolean;verified:boolean;issues:string[]}
const props=defineProps<{app:string;api:(path:string)=>Promise<any>;rows:Row[];empty:number;workflowGaps:number;ticket:string}>()
const {t}=useI18n()
const busy=ref(false),checked=ref(false),failed=ref(false),issues=ref<string[]>([])
let active=true
onBeforeUnmount(()=>{active=false})
const invalid=computed(()=>props.rows.filter(r=>!r.scope||!r.required||!r.verified||!r.route_hash||r.issues.length).length+props.empty+props.workflowGaps)
const delegated=computed(()=>props.rows.filter(r=>r.execution_mode==='on_behalf_of').length)
const ready=computed(()=>checked.value&&!invalid.value&&!issues.value.length&&!failed.value)
const validTicket=computed(()=>/^[a-zA-Z0-9_.:-]{1,128}$/.test(props.ticket))
async function review(download=false){
 if(busy.value||invalid.value)return
 const ticket=props.ticket
 if(download&&(!ready.value||!validTicket.value||!confirm(t('draftConfirm',{n:props.rows.length,ref:ticket}))))return
 busy.value=true;checked.value=false;failed.value=false;issues.value=[]
 try{
  const data=await props.api('certification/'+props.app)
  if(!active)return
  if(![data.members,data.routes,data.sync].every(Array.isArray))throw Error()
  const gaps=new Set<string>()
  const keys=new Set(props.rows.map(r=>r.agent+' '+r.scope))
  const members=new Map<string,any>()
  const routes=new Map<string,any>()
  for(const m of data.members){
   if(members.has(m.agent_id))throw Error()
   members.set(m.agent_id,m)
  }
  for(const r of data.routes){
   const key=(r.agent_id||'—')+' '+r.scope
   if(routes.has(key))throw Error()
   routes.set(key,r)
   if(!keys.has(key))gaps.add(key+' · '+t('missingInventory'))
  }
  for(const row of props.rows){
   const key=row.agent+' '+row.scope
   const m=members.get(row.agent),r=routes.get(key)
   if(m)for(const issue of boundaryIssues(m,row.scope))gaps.add(key+' · '+t(issue))
   if(!m||m.enabled!==true||m.state!=='CURRENT'||m.blocked||!['MATCH','UNRESTRICTED'].includes(m.eligibility)||
      (m.valid_until!=null&&!(Date.parse(m.valid_until)>Date.now()))||data.sync.some((j:any)=>j.agent_id===row.agent))
     gaps.add(row.agent+' · '+t('bindingReview'))
   if(row.execution_mode==='on_behalf_of'&&m?.linked!==true)gaps.add(key+' · '+t('ownerMissing'))
   if(!r||r.required!==true||r.declared!==true||r.policy_enabled!==true||r.finding!=='VERIFIED'||r.covered!==true||r.fleet!=='MATCH')
     gaps.add(key+' · '+t('scopeEvidence'))
   if(r&&(r.expected_mode!==row.execution_mode||r.expected_hash!==row.route_hash))gaps.add(key+' · '+t('scopeDrift'))
  }
  issues.value=[...gaps];checked.value=true
  if(!download||gaps.size||ticket!==props.ticket)return
  const entries=props.rows.map(r=>({app:props.app,agent:r.agent,scope:r.scope,execution_mode:r.execution_mode,route_hash:r.route_hash,reference:ticket}))
  const a=document.createElement('a')
  a.href=URL.createObjectURL(new Blob([JSON.stringify({version:1,entries},null,2)],{type:'application/json'}))
  a.download='scope-draft-'+props.app+'.json';a.click()
  setTimeout(()=>URL.revokeObjectURL(a.href),1000)
 }catch{failed.value=true}finally{busy.value=false}
}
</script>
<template>
 <section class="scope-review">
  <h3>{{t('scopeReview')}}</h3>
  <p>{{t('scopeReviewHelp')}}</p>
  <div class="steps">
   <div><b>01 · {{t('assetTotal')}}</b><strong>{{rows.length}}</strong>{{t('scopeProblems',{n:invalid})}}</div>
   <div><b>02 · {{t('execMode')}}</b><strong>{{rows.length-delegated-rows.filter(r=>!r.execution_mode).length}} / {{delegated}}</strong>{{t('autonomous')}} / {{t('on_behalf_of')}}</div>
   <div><b>03 · {{t('scopeCheck')}}</b><strong>{{ready?'✓':checked?issues.length:'—'}}</strong>{{t(ready?'scopeAligned':'scopePending')}}</div>
  </div>
  <button :disabled="busy||!!invalid" @click="review()">{{t('scopeCheck')}}</button>
  <button :disabled="busy||!ready||!validTicket" @click="review(true)">{{t('draftDownload')}}</button>
  <p role="status">{{t(busy?'scopeBusy':failed?'scopeFailed':invalid?'scopeFix':ready?'draftHint':'scopePending')}}</p>
  <ul v-if="issues.length"><li v-for="issue in issues" :key="issue">{{issue}}</li></ul>
 </section>
</template>
<style scoped>
.scope-review{padding:20px;margin:18px 0;background:#f2f7f9;border-radius:14px;border:1px solid #dae8ed;overflow-wrap:anywhere}
.steps{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(190px,100%),1fr));gap:12px;margin:16px 0}
.steps div{background:white;color:#285263;padding:16px;border-radius:10px;font-size:13px}
.steps strong{display:block;font-size:25px;margin:7px 0;color:#106956}
ul{max-height:220px;overflow:auto;color:#973913}button{margin:0 8px 6px 0}
</style>
