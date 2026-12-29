<script setup lang="ts">
import {computed,onMounted,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import {matches,type Review} from './review'
import type {Route} from './route'
import GatewayInbox from './GatewayInbox.vue'
import {suiteFor} from './suite'

const props=defineProps<{api:(path:string)=>Promise<unknown>}>()
const emit=defineEmits<{review:[id:string],route:[item:Route]}>()
const {t,locale}=useI18n()
const eac=ref<InstanceType<typeof GatewayInbox>>()
const gateway=ref<InstanceType<typeof GatewayInbox>>()
const suite=suiteFor('iam')
const sources=['revocations','operations'] as const
const reviews=ref<Review[]>(),routes=ref<Route[]>()
const busy=ref(false),query=ref(''),page=ref(0),filter=ref('all')
const failed=ref<string[]>([])
const labels={waiting:'rv_waiting',issues:'rv_issues',gaps:'inboxGaps',mine:'rv_mine'}
type Kind=keyof typeof labels
type Task={kind:Kind,title:string,detail:string,meta:string,id:string,open:()=>void,order:number}
async function load(){
  if(busy.value)return
  busy.value=true
  failed.value=[]
  reviews.value=undefined
  routes.value=undefined
  page.value=0
  const results=await Promise.allSettled(sources.map(async source=>{
    const data=await props.api(source)
    if(!Array.isArray(data))throw Error()
    if(source==='revocations') reviews.value=data
    else routes.value=data
  }))
  failed.value=sources.filter((_,i)=>results[i].status==='rejected')
  busy.value=false
}
onMounted(load)
defineExpose({load:()=>{void gateway.value?.load();void eac.value?.load();return load()}})
const tasks=computed(()=>{
  const list:Task[]=[]
  for(const r of reviews.value||[]){
    const kind=matches(r,'waiting')?'waiting':matches(r,'mine')?'mine':matches(r,'issues')?'issues':null
    if(!kind)continue
    list.push({kind,title:r.name,detail:[r.agent_id,r.requested_by,r.reference,r.id].filter(Boolean).join(' · '),
      meta:kind==='issues'?'Keycloak '+(r.keycloak_sync||'—')+' · '+t('rv_receipt')+' '+(r.gateway_receipt||'—'):
        t('rv_expiry')+' '+new Date(r.expires_at).toLocaleString(locale.value),
      id:r.id,open:()=>emit('review',r.id),order:Date.parse(r.expires_at)})
  }
  for(const r of routes.value||[]){
    if(!r.required||r.finding==='VERIFIED')continue
    list.push({kind:'gaps',title:r.application+' · '+r.agent,detail:[r.scope,r.ticket,r.assignee].filter(Boolean).join(' · '),
      meta:t('cov'+r.finding),id:JSON.stringify([r.app_id,r.agent_id,r.scope]),open:()=>emit('route',r),order:0})
  }
  const kinds=Object.keys(labels)
  return list.sort((a,b)=>kinds.indexOf(a.kind)-kinds.indexOf(b.kind)||a.order-b.order)
})
const available=(k:string)=>k==='gaps'?!!routes.value:!!reviews.value
const visible=computed(()=>tasks.value.filter(x=>(filter.value==='all'||x.kind===filter.value)&&
  [x.title,x.detail,x.meta,x.id].join(' ').toLowerCase().includes(query.value.trim().toLowerCase())))
const size=8
watch([filter,query],()=>page.value=0)
</script>
<template>
<section class="inbox" :aria-busy="busy">
 <div class="intro"><p>{{t('inboxHint')}}</p><button v-if="suite.enabled" @click="suite.open(locale==='en-US')" aria-haspopup="dialog">{{t('inboxPlatforms')}} ↗</button></div>
 <div class="external">
  <GatewayInbox ref="gateway" source="gateway" :api="api"/>
  <GatewayInbox ref="eac" source="eac" :api="api"/>
 </div>
 <div class="totals">
  <button v-for="(label,k) in labels" :key="k" :aria-pressed="filter===k" :disabled="!available(k)"
    @click="filter=filter===k?'all':k">{{t(label)}}<strong>{{available(k)?tasks.filter(x=>x.kind===k).length:'—'}}</strong></button>
 </div>
 <p v-if="failed.length" role="alert">{{t('inboxFailed')}} · {{failed.map(k=>t(k)).join(' / ')}}</p>
 <div class="toolbar">
  <input v-model="query" type="search" :placeholder="t('inboxSearch')" :aria-label="t('inboxSearch')">
  <button @click="filter='all';query=''">{{t('inboxReset')}}</button>
 </div>
 <div class="queue-body" v-if="busy||visible.length||!failed.length">
  <p role="status" v-if="busy">{{t('opLoading')}}</p>
  <p v-else-if="!visible.length&&!failed.length" role="status">{{t('inboxEmpty')}}</p>
  <article v-for="item in visible.slice(page*size,(page+1)*size)" :key="item.id">
   <span :class="item.kind">{{t(labels[item.kind])}}</span>
   <div><b>{{item.title}}</b><small>{{item.detail}}</small><small>{{item.meta}}</small></div>
   <button @click="item.open()" :aria-label="t('opDetails')+' · '+item.title">{{t('opDetails')}} →</button>
  </article>
 </div>
 <div class="pager" v-if="visible.length>size">
  <button :disabled="!page" @click="page--">{{t('inboxPrev')}}</button>
  {{page+1}} / {{Math.ceil(visible.length/size)}}
  <button :disabled="(page+1)*size>=visible.length" @click="page++">{{t('inboxNext')}}</button>
 </div>
</section>
</template>
<style scoped>
.external{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,420px),1fr));gap:14px;container-type:inline-size}
.inbox{display:grid;gap:16px;grid-template-columns:minmax(0,1fr);overflow-wrap:anywhere}
.intro,.toolbar{display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:10px}
.intro p{margin:0;flex:1 1 320px;color:var(--suite-muted);line-height:1.7}
.totals{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}
.totals button,.queue-body{background:white;border:1px solid var(--suite-line);border-radius:var(--suite-radius);box-shadow:var(--suite-shadow)}
.totals button{text-align:left;padding:16px;color:var(--suite-muted);white-space:normal}
.totals button[aria-pressed=true]{background:var(--suite-tint);border-color:var(--suite-brand)}
strong{display:block;font-size:26px;color:var(--suite-ink);margin-top:8px}
.toolbar input{flex:1 1 180px;min-width:0}
article{display:grid;grid-template-columns:140px minmax(0,1fr) auto;align-items:center;padding:16px;gap:14px}
article+article{border-top:1px solid var(--suite-line)}
article span{justify-self:start;border-radius:8px;background:var(--suite-tint);color:var(--suite-hover);padding:6px 10px;font-size:13px}
article .issues,article .gaps,[role=alert]{color:#91450b;background:#fff3df}
article small{display:block;color:var(--suite-muted);margin-top:5px;line-height:1.5}
article button{color:var(--suite-brand);border:none;font-weight:600}
[role=alert],.queue-body p{margin:0;padding:16px;border-radius:10px}
@media(max-width:850px){
 .totals{grid-template-columns:repeat(2,minmax(0,1fr))}
 article{grid-template-columns:minmax(0,1fr) auto;gap:10px}
 article div{grid-column:1/-1;grid-row:2}
 article button{padding:6px}
}
</style>
