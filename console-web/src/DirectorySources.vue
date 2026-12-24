<script setup lang="ts">
import {ref,onMounted} from 'vue'
import {useI18n} from 'vue-i18n'
const {t}=useI18n()
const props=defineProps<{api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
type Source={source:string;enabled:boolean;revision:number;status:string;started_at:string;overdue:boolean;people:number;groups:number}
type Run={id:string;started_at:string;finished_at:string|null;stage:string;status:string;applying:boolean;changes:number|null;writes:number|null;conflicts:number|null}
const sources=ref<Source[]>([]),history=ref<Run[]>([]),selected=ref(''),busy=ref(false),error=ref('')
const base='directory/sources'
async function load(name=selected.value){
  if(busy.value)return
  busy.value=true
  error.value=''
  history.value=[]
  try{
    sources.value=await props.api(base)
    selected.value=sources.value.find(s=>s.source===name)?.source||sources.value[0]?.source||''
    if(selected.value)history.value=await props.api(base+'/'+selected.value+'/runs')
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
