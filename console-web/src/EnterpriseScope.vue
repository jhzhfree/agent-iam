<script setup lang="ts">
import {nextTick,watch,computed,onMounted,onBeforeUnmount,ref} from 'vue'
import {boundaryIssues} from './scopeBoundary'
import {useI18n} from 'vue-i18n'
const props=defineProps<{api:(path:string)=>Promise<any>}>()
defineEmits<{inspect:[id:string]}>()
const {t,locale}=useI18n()
type App={id:string,name:string}
type Member={scopes:string,role_scopes:string|null,agent_id:string,agent:string,enabled:boolean,linked:boolean,eligibility:string,blocked:string|null,state:string,valid_until:string|null,role_name:string|null}
type Route={agent_id:string|null,agent:string|null,scope:string,target:string|null,resource:string|null,expected_mode:string,execution_mode:string,expected_hash:string,required:boolean,declared:boolean,policy_enabled:boolean,finding:string,covered:boolean,fleet:string}
type Item={app:App,member?:Member,route?:Route,issues:string[]}
function assess(app:App,data:{members:Member[],routes:Route[],sync:{agent_id:string}[]}):Item[]{
 if(![data.members,data.routes,data.sync].every(Array.isArray))throw Error()
 const members=new Map(data.members.map(m=>[m.agent_id,m]))
 const pending=new Set(data.sync.map(j=>j.agent_id))
 const assigned=new Set<string>()
 const keys=new Set<string>()
 if(members.size!==data.members.length)throw Error()
 const rows:Item[]=data.routes.map(route=>{
  const key=JSON.stringify([route.agent_id,route.scope])
  if(keys.has(key)||typeof route.scope!=='string')throw Error()
  keys.add(key)
  const issues:string[]=[]
  const member=route.agent_id?members.get(route.agent_id):undefined
  if(!member)issues.push('missingInventory')
  else{
   assigned.add(member.agent_id)
   issues.push(...boundaryIssues(member,route.scope))
   if(member.enabled!==true||member.state!=='CURRENT'||member.blocked||
     !['MATCH','UNRESTRICTED'].includes(member.eligibility)||pending.has(member.agent_id)||
     (member.valid_until!=null&&!(Date.parse(member.valid_until)>Date.now())))issues.push('bindingReview')
   if(route.expected_mode==='on_behalf_of'&&member.linked!==true)issues.push('ownerMissing')
  }
  if(route.required!==true||route.declared!==true||route.policy_enabled!==true||
     route.finding!=='VERIFIED'||route.covered!==true||route.fleet!=='MATCH')issues.push('scopeEvidence')
  if(!['on_behalf_of','autonomous'].includes(route.expected_mode)||
     route.expected_mode!==route.execution_mode||!/^[a-f0-9]{64}$/.test(route.expected_hash))issues.push('scopeDrift')
  return {app,member,route,issues}
 })
 for(const member of members.values())if(!assigned.has(member.agent_id))rows.push({app,member,issues:['ecEmpty']})
 return rows.length?rows:[{app,issues:['ecEmpty']}]
}
const rows=ref<Item[]>([]),busy=ref(false),failed=ref(false),total=ref(0),done=ref(0)
const query=ref(''),mode=ref(''),only=ref(false),limit=ref(40),stamp=ref('')
const focus=ref<Item>(),trace=ref<HTMLElement>()
watch([query,mode,only],()=>{focus.value=undefined})
async function openTrace(item:Item){
 focus.value=item
 await nextTick()
 trace.value?.scrollIntoView({block:'nearest'})
}
const related=computed(()=>focus.value?.route?.agent_id?rows.value.filter(x=>
 x.route?.agent_id===focus.value?.route?.agent_id&&x!==focus.value):[])
const path=computed(()=>{
 const x=focus.value
 if(!x?.route)return []
 const m=x.member,r=x.route
 const subject=r.expected_mode==='autonomous'?'autonomous':r.expected_mode==='on_behalf_of'?
  (m?.linked?'pathLinked':'ownerMissing'):'pathUnknown'
 return [
  ['pathSubject',t(subject),subject==='ownerMissing'||subject==='pathUnknown'],
  ['pathAgent',m?.agent||r.agent||'—',!m||x.issues.includes('pathBinding')],
  ['pathApp',x.app.name+' · '+(m?(m.role_name||t('pathDirect')):'—'),x.issues.includes('pathRole')],
  ['routeScope',r.scope,x.issues.includes('pathConflict')||!r.policy_enabled],
  ['pathResource',[r.target,r.resource].filter(Boolean).join(' → ')||'—',false]
 ] as [string,string,boolean][]
})
let generation=0
async function load(){
 focus.value=undefined
 const token=++generation
 busy.value=true;failed.value=false;rows.value=[];done.value=total.value=0;limit.value=40;stamp.value=''
 try{
  const apps:App[]=await props.api('certification')
  if(token!==generation)return
  if(!Array.isArray(apps)||new Set(apps.map(a=>a.id)).size!==apps.length)throw Error()
  total.value=apps.length
  const result:Item[][]=[]
  let cursor=0
  async function worker(){
   while(cursor<apps.length&&token===generation){
    const index=cursor++,app=apps[index]
    try{result[index]=assess(app,await props.api('certification/'+encodeURIComponent(app.id)))}
    catch{result[index]=[{app,issues:['ecUnknown']}]}
    if(token===generation)done.value++
   }
  }
  await Promise.all([worker(),worker(),worker()])
  if(token===generation){rows.value=result.flat();stamp.value=new Date().toLocaleString(locale.value)}
 }catch{if(token===generation)failed.value=true}
 finally{if(token===generation)busy.value=false}
}
onMounted(load)
onBeforeUnmount(()=>generation++)
defineExpose({load})
const routes=computed(()=>rows.value.filter(x=>x.route))
const unknown=computed(()=>rows.value.filter(x=>x.issues.includes('ecUnknown')).length)
const aligned=computed(()=>routes.value.filter(x=>!x.issues.length).length)
const filtered=computed(()=>rows.value.filter(({app,member,route,issues})=>
 (!only.value||issues.length)&&(!mode.value||route?.expected_mode===mode.value)&&
 [app.name,app.id,member?.agent,member?.agent_id,member?.role_name,route?.agent_id,route?.scope,route?.target,route?.resource].join(' ').toLowerCase().includes(query.value.toLowerCase())))
</script>
<template>
<section class="enterprise">
 <h2>{{t('ecTitle')}}</h2>
 <p>{{t('ecHint')}}</p>
 <button :disabled="busy" @click="load">{{t('ecReload')}}</button> <small>{{stamp}}</small>
 <p v-if="busy" role="status">{{done}} / {{total}}</p>
 <p v-else-if="failed" role="alert">{{t('scopeFailed')}}</p>
 <template v-else>
  <div class="numbers">
   <div>{{t('acapplications')}}<strong>{{total}}</strong></div>
   <div>{{t('ecAligned')}}<strong>{{aligned}} / {{routes.length}}</strong></div>
   <div>{{t('ecGaps')}}<strong>{{rows.length-aligned-unknown}}</strong></div>
   <div>{{t('ecUnknown')}}<strong>{{unknown}}</strong></div>
  </div>
  <p v-if="unknown" role="alert">{{t('ecIncomplete')}}</p>
  <div class="selectors">
   <input type="search" v-model.trim="query" :placeholder="t('ecSearch')" :aria-label="t('ecSearch')">
   <select v-model="mode" :aria-label="t('execMode')"><option value="">{{t('acAll')}}</option><option v-for="m in ['autonomous','on_behalf_of']" :key="m" :value="m">{{t(m)}}</option></select>
   <label><input type="checkbox" v-model="only">{{t('ecOnly')}}</label>
  </div>
  <section class="trace" v-if="focus?.route" ref="trace">
   <div class="bar"><b>{{t('pathTitle')}}</b><button @click="focus=undefined">{{t('pathClose')}}</button></div>
   <ol><li v-for="[label,value,risk] in path" :key="label" :class="{risk}">
    <small>{{t(label)}}</small><b>{{value}}</b>
   </li></ol>
   <p>{{t('pathHint')}}</p>
   <p :class="focus.issues.length?'warn':'ok'">{{focus.issues.map(k=>t(k)).join(' · ')||t('scopeAligned')}}</p>
   <details v-if="focus.member"><summary>{{t('pathProof')}}</summary>
    <p>{{t('agent_id')}} · {{focus.member.agent_id}}</p>
    <p>{{t('scopes')}} · {{focus.member.scopes||'—'}}</p>
    <p>{{t('crCeiling')}} · {{focus.member.role_scopes||'—'}}</p>
    <p>{{t('sdBlocked')}} · {{focus.member.blocked||'—'}}</p>
   </details>
   <div v-if="related.length"><p>{{t('pathRelated',{n:related.length})}}</p>
    <button v-for="peer in related" :key="peer.app.id+' '+peer.route?.scope" @click="focus=peer">{{peer.app.name}} · {{peer.route?.scope}}</button>
   </div>
  </section>
  <p v-if="!filtered.length">{{t('noAssets')}}</p>
  <article v-for="x in filtered.slice(0,limit)" :key="[x.app.id,x.member?.agent_id||x.route?.agent_id,x.route?.scope].join(':')">
   <div><details><summary>{{x.app.name}}</summary><small>{{x.app.id}}<br>{{x.member?.agent_id||x.route?.agent_id}}</small></details><small>{{x.member?.agent||x.route?.agent||x.route?.agent_id||'—'}} · {{x.member?.role_name||'—'}}</small></div>
   <div>{{x.route?.scope||'—'}}<small>{{[x.route?.target,x.route?.resource].filter(Boolean).join(' → ')||'—'}}</small></div>
   <div>{{x.route?.expected_mode?t(x.route.expected_mode):'—'}}<small>{{x.member?.state}} · {{x.route?.fleet}}</small></div>
   <div :class="x.issues.length?'warn':'ok'">{{x.issues.map(k=>t(k)).join(' · ')||t('scopeAligned')}}</div>
   <div class="actions"><button v-if="x.route" :aria-pressed="focus===x" @click="openTrace(x)">{{t('pathTitle')}}</button>
   <button @click="$emit('inspect',x.app.id)">{{t('ecOpen')}}</button></div>
  </article>
  <button v-if="filtered.length>limit" @click="limit+=40">{{t('ecMore')}}</button>
 </template>
</section>
</template>
<style scoped>
.trace{background:#f1f7fa;border:1px solid #d1e4eb;border-radius:14px;padding:18px;margin:8px 0 16px}
.bar,.actions{display:flex;align-items:center;justify-content:space-between;gap:6px;flex-wrap:wrap}
.trace ol{list-style:none;padding:0;display:grid;grid-template-columns:repeat(5,minmax(0,1fr));gap:18px}
.trace li{position:relative;background:white;border-radius:10px;padding:12px;border-top:3px solid #187669}
.trace li.risk{border-color:#c96014;color:#8c400b;background:#fff6ec}
.trace li:not(:last-child)::after{content:'→';position:absolute;top:36%;right:-16px;color:#597484}
.actions button[aria-pressed=true]{background:#145c62;color:white}
@media(max-width:900px){.trace ol{grid-template-columns:1fr}.trace li:not(:last-child)::after{content:'↓';top:auto;bottom:-20px;right:50%}}

.enterprise{overflow-wrap:anywhere;padding:clamp(12px,2vw,26px);background:white;border:1px solid #dde6ee;border-radius:18px;margin-top:14px}summary{font-weight:650;cursor:pointer}.selectors label{flex-direction:row}.selectors input[type=checkbox]{width:auto}article:hover{background:#f6fafb}
.numbers,.selectors,article{display:grid;gap:16px;align-items:center;padding:18px 0}
.numbers{grid-template-columns:repeat(4,1fr);background:linear-gradient(115deg,#112844,#07635f);color:#d4f5ed;border-radius:16px;padding:22px;margin-top:18px}
strong,small{display:block}strong{font-size:26px;color:white}small{color:#52667c;margin-top:6px}
.selectors{grid-template-columns:2fr 1fr 1fr}.selectors label{display:flex;gap:8px;align-items:center}
article{grid-template-columns:1.2fr 1.4fr 1fr 1.4fr auto;border-top:1px solid #dce5ef;font-size:14px}
.warn,[role=alert]{color:#93450c}.ok{color:#056858}
@media(max-width:850px){article,.selectors,.numbers{grid-template-columns:repeat(2,minmax(0,1fr))}}
@media(max-width:480px){article,.selectors{grid-template-columns:1fr}}
</style>
