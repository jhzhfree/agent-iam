<script setup lang="ts">
import {computed,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{app:string,api:(path:string,method?:string)=>Promise<any>,members:{agent_id:string,agent:string}[]}>()
const {t,locale}=useI18n()
type Usage={agent_id:string,scope:string,expected_mode:string|null,decisions:number,last_seen:string|null,lease:string,activity:string,valid_until:string|null,sampled_at:string}
const rows=ref<Usage[]>(),busy=ref(false),error=ref(false),filter=ref('all')
const requested=ref<Record<string,string>>({})
const names=computed(()=>new Map(props.members.map(m=>[m.agent_id,m.agent])))
const warn=(r:Usage)=>['EXPIRED','EXPIRING'].includes(r.lease)
const quiet=(r:Usage)=>r.activity==='NO_RECORD'&&!['DISABLED','EXPIRED'].includes(r.lease)
const counts=computed(()=>[rows.value?.length,rows.value?.filter(quiet).length,rows.value?.filter(warn).length])
const visible=computed(()=>rows.value?.filter(r=>filter.value==='all'||(filter.value==='quiet'?quiet(r):warn(r))))
const date=(s:string)=>new Date(s).toLocaleString(locale.value)
async function load(){
 busy.value=true;rows.value=undefined;error.value=false;filter.value='all'
 try{
  const response=await props.api('certification/'+props.app+'/usage')
  if(!Array.isArray(response))throw Error()
  rows.value=response
 }catch{error.value=true}
 finally{busy.value=false}
}
async function requestReview(id:string){
 if(busy.value||requested.value[id]||!names.value.has(id))return
 if(!confirm(t('lpRequest')+' · '+names.value.get(id)+'\n'+id+'\n'+t('rv_scope')))return
 busy.value=true;error.value=false
 try{
  const result=await props.api('agents/'+id+'/revoke-credentials','POST')
  if(result.state!=='PENDING'||!result.id)throw Error()
  requested.value[id]=result.id
 }catch{error.value=true}
 finally{busy.value=false}
}
</script>
<template>
<details class="usage">
 <summary>{{t('lpTitle')}}</summary>
 <p>{{t('lpNote')}}</p>
 <button :disabled="busy" @click="load">{{t('lpScan')}}</button>
 <small v-if="rows?.length">{{date(rows[0].sampled_at)}}</small>
 <p role="alert" v-if="error">{{t('lpError')}}</p>
 <template v-if="rows">
  <div class="chips"><button v-for="(key,i) in ['all','quiet','expiry']" :key="key" :aria-pressed="key===filter" @click="filter=key">{{t('lp'+key)}} · {{counts[i]}}</button></div>
  <p v-if="!visible?.length">{{t('crEmpty')}}</p>
  <div class="record" v-for="r in visible" :key="r.agent_id+r.scope">
   <div><b>{{names.get(r.agent_id)||r.agent_id}}</b><small>{{r.scope}} · {{r.expected_mode?t(r.expected_mode):'—'}}</small></div>
   <div>{{t('lp'+r.activity)}} · {{r.decisions}}<small v-if="r.last_seen">{{date(r.last_seen)}}</small></div>
   <div :class="{risk:warn(r)}">{{t('lp'+r.lease)}}<small v-if="r.valid_until">{{date(r.valid_until)}}</small></div>
   <div>{{t(warn(r)?'lpRenew':quiet(r)?'lpReduce':r.activity==='UNKNOWN'?'lpRegister':'lpNormal')}}</div>
  </div>
  <details v-if="rows.length" class="review">
   <summary>{{t('lpEmergency')}}</summary><p>{{t('rv_scope')}}</p>
   <div v-for="id in new Set(rows.map(r=>r.agent_id))" :key="id">
    {{names.get(id)}} · {{id}}
    <span v-if="requested[id]" role="status">{{t('rv_PENDING')}} · {{requested[id]}}</span>
    <button v-else :disabled="busy||!names.has(id)" @click="requestReview(id)">{{t('lpRequest')}}</button>
   </div>
  </details>
 </template>
</details>
</template>
<style scoped>
.usage{padding:18px;margin:18px 0;background:#eff6f7;border:1px solid #d4e6e9;border-radius:14px;overflow-wrap:anywhere}
summary{cursor:pointer;font-weight:650;color:#134d59}
.chips,.review div{display:flex;flex-wrap:wrap;gap:10px;margin:14px 0;align-items:center}
.chips button[aria-pressed=true]{background:#125c60;color:white}
.record{display:grid;grid-template-columns:1.3fr 1fr 1fr 1fr;gap:14px;align-items:center;background:white;border-radius:10px;padding:15px;margin:8px 0;font-size:14px}
.record small{display:block;color:#506276;margin-top:6px}
.risk,.review summary{color:#914000}.review{padding-top:12px}
@media(max-width:820px){.record{grid-template-columns:1fr 1fr}}
</style>
