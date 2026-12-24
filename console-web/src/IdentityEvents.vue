<script setup lang="ts">
import {onMounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const {t}=useI18n()
const props=defineProps<{api:(path:string,method?:string)=>Promise<any>}>()
type Job={id:string;owner_id:string;attempts:number;created_at:string;last_attempt:string|null;next_attempt:string|null;alert:boolean}
type Entry={id:string;owner_id:string;actor:string;event_type:string;created_at:string;detail:string}
const owner=ref(''),type=ref(''),error=ref(''),busy=ref(false)
const summary=ref<{total:number;alerts:number;due:number}>()
const jobs=ref<Job[]>([]),events=ref<Entry[]>([]),history=ref<string[]>([])
async function query(cursors:string[]=[]){
  if(busy.value)return
  busy.value=true
  error.value=''
  summary.value=undefined
  jobs.value=[]
  events.value=[]
  const params=new URLSearchParams()
  if(owner.value)params.set('owner',owner.value)
  const pending='directory/pending?'+params
  const totals='directory/pending/summary?'+params
  if(type.value)params.set('type',type.value)
  if(cursors.length)params.set('before',cursors[cursors.length-1])
  try{
    const [queue,counts,rows]=await Promise.all([props.api(pending),props.api(totals),props.api('directory/events?'+params)])
    summary.value=counts
    jobs.value=queue
    events.value=rows
    history.value=cursors
  }catch{error.value=t('error')}
  finally{busy.value=false}
}
async function retry(job:Job){
  if(busy.value||!confirm(t('retryDisable')+' · '+job.owner_id+' · '+job.id))return
  busy.value=true
  let message=''
  try{
    const result=await props.api('directory/pending/'+job.id+'/retry','POST')
    if(!result.completed)message=t('syncFailed')
  }catch{message=t('error')}
  finally{busy.value=false}
  await query()
  if(message)error.value=message
}
onMounted(()=>query())
defineExpose({load:()=>query()})
</script>
<template>
 <section id="identity-events">
  <form @submit.prevent="query()">
   <div class="fields">
    <label>{{t('owner_id')}}<input v-model.trim="owner" :disabled="busy" placeholder="UUID" @input="history=[];summary=undefined;jobs=[];events=[]"></label>
    <label>{{t('event_type')}}<input v-model.trim="type" :disabled="busy" placeholder="DIRECTORY_SYNC_FAILED" @input="history=[];events=[]"></label>
   </div>
   <button :disabled="busy">{{t('refresh')}}</button>
  </form>
  <p role="alert">{{error}}</p>
  <h2>{{t('pendingDisable')}}</h2>
  <p v-if="summary" id="disable-summary" :class="{error:summary.alerts>0}">{{t('queueTotals',summary)}}</p>
  <p v-if="!busy&&!jobs.length&&!error">{{t('empty')}}</p>
  <p v-for="j in jobs" :key="j.id">
   {{j.owner_id}} · {{t('attempts')}} {{j.attempts}} · {{new Date(j.last_attempt||j.created_at).toLocaleString()}}
   <strong v-if="j.alert" class="error">{{t('manualRequired')}}</strong>
   <span v-else-if="j.next_attempt">{{t('nextRetry')}} {{new Date(j.next_attempt).toLocaleString()}}</span>
   <button :disabled="busy" @click="retry(j)">{{t('retryDisable')}}</button>
  </p>
  <h2>{{t('identity')}}</h2>
  <section class="table">
   <table v-if="events.length">
    <thead><tr><th v-for="key in ['created_at','event_type','owner_id','actor','target']" :key="key">{{t(key)}}</th></tr></thead>
    <tbody><tr v-for="r in events" :key="r.id">
     <td>{{new Date(r.created_at).toLocaleString()}}</td><td>{{r.event_type}}</td>
     <td><button :disabled="busy" @click="owner=r.owner_id;query()">{{r.owner_id}}</button></td>
     <td>{{r.actor}}</td><td>{{r.detail}}</td>
    </tr></tbody>
   </table>
   <p v-else-if="!busy&&!error">{{t('empty')}}</p>
  </section>
  <button :disabled="busy||!history.length" @click="query(history.slice(0,-1))">{{t('newer')}}</button>
  <button :disabled="busy||events.length!==50" @click="query([...history,events[49].id])">{{t('older')}}</button>
 </section>
</template>
