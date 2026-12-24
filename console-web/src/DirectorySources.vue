<script setup lang="ts">
import {ref,onMounted} from 'vue'
import {useI18n} from 'vue-i18n'
const {t}=useI18n()
const props=defineProps<{api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
type Source={source:string;enabled:boolean;revision:number;status:string;started_at:string;overdue:boolean;people:number;groups:number}
type Run={id:string;started_at:string;finished_at:string|null;stage:string;status:string;applying:boolean;changes:number|null;writes:number|null;conflicts:number|null}
const sources=ref<Source[]>([]),history=ref<Run[]>([]),selected=ref(''),busy=ref(false),error=ref('')
const base='directory/sources'
type Relation={owner_id:string;user_name:string;active:boolean;agent_id:string|null;agent_name:string|null;app_id:string|null;application_name:string|null;permission_group:string|null;directory_group:string|null;protection_id:string|null;scope:string|null;execution_mode:string|null;workforce_client_id:string|null;valid_until:string|null;finding:string}
const links=ref<Relation[]>([]),owner=ref(''),offset=ref(0)
async function fetchLinks(start:number){
  const params=new URLSearchParams({offset:String(start)})
  if(owner.value)params.set('owner',owner.value)
  links.value=await props.api(base+'/'+selected.value+'/relations?'+params)
  offset.value=start
}
async function search(start:number){
  if(busy.value)return
  busy.value=true
  error.value=''
  links.value=[]
  try{await fetchLinks(start)}
  catch{error.value=t('error')}
  finally{busy.value=false}
}
async function load(name=selected.value){
  if(busy.value)return
  busy.value=true
  error.value=''
  history.value=[]
  if(name!==selected.value)owner.value=""
  links.value=[]
  offset.value=0
  try{
    sources.value=await props.api(base)
    selected.value=sources.value.find(s=>s.source===name)?.source||sources.value[0]?.source||''
    if(selected.value){
      history.value=await props.api(base+'/'+selected.value+'/runs')
      await fetchLinks(0)
    }
  }catch{error.value=t('error')}
  finally{busy.value=false}
}
async function toggle(s:Source){
  if(busy.value||!confirm(t(s.enabled?'pauseConfirm':'resumeConfirm')+' · '+s.source))return
  busy.value=true
  let failed=false
  try{await props.api(base+'/'+s.source,'PUT',{enabled:!s.enabled,revision:s.revision})}
  catch{failed=true}
  finally{busy.value=false}
  await load(s.source)
  if(failed)error.value=t('error')
}
const date=(value:string|null)=>value?new Date(value).toLocaleString():'—'
onMounted(()=>load())
defineExpose({load:()=>load()})
</script>
<template>
 <section id="directory-sources">
  <p>{{t('sourceHelp')}}</p>
  <p v-if="error" role="alert" class="error">{{error}}</p>
  <p v-if="!busy&&!sources.length&&!error">{{t('empty')}}</p>
  <section class="table" v-if="sources.length">
   <table><thead><tr><th v-for="key in ['syncSource','syncPeople','syncGroups','syncLast','syncState','syncControl']" :key="key">{{t(key)}}</th></tr></thead>
    <tbody><tr v-for="s in sources" :key="s.source">
     <td><button :disabled="busy" :aria-pressed="selected===s.source" @click="load(s.source)">{{s.source}}</button></td>
     <td>{{s.people}}</td><td>{{s.groups}}</td><td>{{date(s.started_at)}}</td>
     <td><strong :class="{error:s.enabled&&(s.overdue||['FAILED','CONFLICT','STALE'].includes(s.status))}">{{t('run'+(!s.enabled?'PAUSED':s.overdue?'OVERDUE':s.status))}}</strong></td>
     <td><button :disabled="busy" @click="toggle(s)">{{t(s.enabled?'pauseSync':'resumeSync')}}</button></td>
    </tr></tbody>
   </table>
  </section>
  <template v-if="selected">
   <section id="source-links">
    <h2>{{selected}} · {{t('linkInventory')}}</h2>
    <p>{{t('linkNotice')}}</p>
    <form @submit.prevent="search(0)">
     <label>{{t('owner_id')}}<input v-model.trim="owner" placeholder="UUID" :disabled="busy" @input="links=[];offset=0"></label>
     <button :disabled="busy">{{t('refresh')}}</button>
    </form>
    <section class="table">
     <table v-if="links.length">
      <thead><tr><th v-for="key in ['owner_id','agent_id','app_id','linkGroups','linkRoute','linkClient','linkFinding']" :key="key">{{t(key)}}</th></tr></thead>
      <tbody><tr v-for="r in links.slice(0,50)" :key="[r.owner_id,r.agent_id,r.app_id,r.protection_id].join('/')">
       <td><button :disabled="busy" @click="owner=r.owner_id;search(0)">{{r.user_name}}</button> · {{t(String(r.active))}}<br>{{r.owner_id}}</td>
       <td>{{r.agent_name||'—'}}<br>{{r.agent_id}}</td>
       <td>{{r.application_name||'—'}}<br>{{r.app_id}}</td>
       <td>{{r.permission_group||'—'}}<br>{{r.directory_group||'—'}}</td>
       <td>{{r.scope||'—'}}<br>{{r.execution_mode?t(r.execution_mode):''}}
        <details v-if="r.protection_id"><summary>{{t('linkEvidence')}}</summary>{{r.protection_id}}<br>{{date(r.valid_until)}}</details>
       </td>
       <td>{{r.workforce_client_id||'—'}}</td>
       <td>{{t('finding'+r.finding)}}</td>
      </tr></tbody>
     </table>
     <p v-else-if="!busy&&!error">{{t('empty')}}</p>
    </section>
    <button :disabled="busy||offset===0" @click="search(offset-50)">{{t('linkPrev')}}</button>
    <button :disabled="busy||links.length<=50" @click="search(offset+50)">{{t('linkNext')}}</button>
   </section>
   <h2>{{selected}} · {{t('runHistory')}}</h2>
   <p>{{t('countNote')}}</p>
   <section class="table">
    <table><thead><tr><th v-for="key in ['syncLast','syncEnd','syncMode','syncStage','syncState','syncChanges','syncConflicts','syncWrites']" :key="key">{{t(key)}}</th></tr></thead>
     <tbody><tr v-for="r in history" :key="r.id">
      <td>{{date(r.started_at)}}</td><td>{{date(r.finished_at)}}</td>
      <td>{{t(r.applying?'syncApply':'syncPreview')}}</td><td>{{t(r.stage==='USERS'?'syncPeople':'syncGroups')}}</td>
      <td :class="{error:['FAILED','CONFLICT','STALE'].includes(r.status)}">{{t('run'+r.status)}}</td>
      <td>{{r.changes??'—'}}</td><td>{{r.conflicts??'—'}}</td><td>{{r.writes??'—'}}</td>
     </tr></tbody>
    </table>
   </section>
  </template>
 </section>
</template>
