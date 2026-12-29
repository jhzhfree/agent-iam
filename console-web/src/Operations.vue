<script setup lang="ts">
import {computed,ref,onMounted,onUnmounted,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import RiskOverview from './RiskOverview.vue'
const overview=ref<InstanceType<typeof RiskOverview>>()
import Glyph from './Glyph.vue'
import type {Route} from './route'
import RouteHistory from './RouteHistory.vue'
import RouteGraph from './RouteGraph.vue'
const graph=ref(false)
const props=defineProps<{initialRoute?:Route,api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
defineEmits<{inspect:[id:string],reviews:[]}>()
const {t,locale}=useI18n()
const rows=ref<Route[]>([]),busy=ref(false),failed=ref(false),time=ref<Date>(),selected=ref<Route>()
const state=ref('ALL'),query=ref(''),app=ref(''),ticket=ref(''),page=ref(0),message=ref('')
const applications=computed(()=>Array.from(new Map(rows.value.map(r=>[r.app_id,r.application]))))
const scope=computed(()=>rows.value.filter(r=>!app.value||r.app_id===app.value))
const required=computed(()=>scope.value.filter(r=>r.required))
const verified=computed(()=>required.value.filter(r=>r.finding==='VERIFIED').length)
const gaps=computed(()=>required.value.length-verified.value)
const rate=computed(()=>required.value.length?Math.floor(1000*verified.value/required.value.length)/10:0)
const segments=computed(()=>[verified.value,gaps.value,scope.value.length-required.value.length])
const types=['llm','mcp','agent','api']
const bars=computed(()=>types.map(k=>{
 const items=required.value.filter(r=>r.scope.split(':')[1]===k)
 return {total:items.length,good:items.filter(r=>r.finding==='VERIFIED').length}
}))
const max=computed(()=>Math.max(1,...bars.value.map(b=>b.total)))
const filtered=computed(()=>scope.value.filter(r=>(state.value==='ALL'||(state.value==='GAPS'?r.required&&r.finding!=='VERIFIED':state.value==='VERIFIED'?r.finding==='VERIFIED':r.state===state.value))&&
 [r.scope,r.application,r.agent,r.ticket,r.assignee,r.finding,t('cov'+r.finding),r.agent_id,r.app_id].join(' ').toLowerCase().includes(query.value.toLowerCase())))
watch([app,state,query],()=>{page.value=0})
const modal=ref<HTMLDialogElement>()
function choose(r:Route){
 selected.value=r
 ticket.value=r.state==='OPEN'?r.ticket||'':''
 message.value=''
 modal.value?.showModal()
}
let pendingRoute=props.initialRoute
const unavailable=ref(false)
async function load(){
 void overview.value?.load()
 if(busy.value)return
 busy.value=true
 try{
  rows.value=await props.api('operations')
  const target=pendingRoute
  if(target){
   pendingRoute=undefined
   const fresh=rows.value.find(r=>r.agent_id===target.agent_id&&r.app_id===target.app_id&&r.scope===target.scope)
   if(fresh)choose(fresh)
   else unavailable.value=true
  }
  time.value=new Date()
  failed.value=false
  if(!applications.value.some(([id])=>id===app.value))app.value=''
  if(page.value*8>=filtered.value.length)page.value=0
 }catch{failed.value=true}
 finally{busy.value=false}
}
async function submit(){
 const r=selected.value
 if(!r||busy.value||failed.value)return
 busy.value=true
 try{
  await props.api('operations','POST',{app_id:r.app_id,agent_id:r.agent_id,scope:r.scope,revision:r.revision,
   action:r.state==='TODO'?'CLAIM':'CLOSE',ticket:ticket.value})
  modal.value?.close()
 }catch{message.value=t('opConflict')}
 finally{busy.value=false;await load()}
}
let timer:number
onMounted(()=>{load();timer=window.setInterval(()=>{if(!document.hidden&&!modal.value?.open)load()},60000)})
onUnmounted(()=>clearInterval(timer))
defineExpose({load})
</script>
<template>
<div id="operations">
 <p v-if="unavailable" role="status">{{t('inboxMissing')}}</p>
 <RiskOverview ref="overview" :api="api" @reviews="$emit('reviews')"/>
 <div class="opline"><span role="status" :class="{stale:failed}">{{failed?t('opStale'):time?t('opTime')+' '+time.toLocaleTimeString(locale):t('opLoading')}}</span>
 <select :aria-label="t('applications')" v-model="app"><option value="">{{t('opAllApps')}}</option><option v-for="[id,name] in applications" :key="id" :value="id">{{name}} · {{id.slice(0,6)}}</option></select></div>
 <template v-if="time">
 <div class="summary-grid">
  <button v-for="(k,i) in ['opRoutes','opVerified','opGaps','opOpen']" :key="k" @click="state=['ALL','VERIFIED','GAPS','OPEN'][i];query=''">
   <span class="tile-icon"><Glyph :name="['bindings','gateway','risk','audit'][i]"/></span>
   <span>{{t(k)}}<strong>{{[scope.length,verified,gaps,scope.filter(r=>r.state==='OPEN').length][i]}}</strong></span>
  </button>
 </div>
 <div class="charts">
  <section><h2>{{t('opEvidence')}}</h2>
   <div class="ring-layout">
    <div class="ring" :style="{background:required.length?'conic-gradient(#099e89 '+rate+'%, #ffb258 0)':'#e6ecf2'}">
     <div><b>{{required.length?rate+'%':'—'}}</b><small>{{t('opRate')}}</small></div>
    </div>
    <div class="legend"><div v-for="(k,i) in ['opVerified','opGaps','covEXTRA']" :key="k"><i/>{{t(k)}}<b>{{segments[i]}}</b></div></div>
   </div>
  </section>
  <section><h2>{{t('opKinds')}} <small>{{t('opRatio')}}</small></h2>
   <div v-for="(bar,i) in bars" :key="i" class="bar"><b>{{types[i].toUpperCase()}}</b>
    <div><i :style="{width:bar.good/max*100+'%'}"/><i :style="{width:(bar.total-bar.good)/max*100+'%'}"/></div>
    <span>{{bar.good}} / {{bar.total}}</span>
   </div>
  </section>
 </div>
 <section class="queue">
  <div class="view-switch">
   <h2>{{t('opQueue')}} <small>{{filtered.length}}</small></h2>
   <div class="states"><button :aria-pressed="!graph" @click="graph=false">{{t('listView')}}</button><button id="graph-mode" :aria-pressed="graph" @click="graph=true">{{t('graphView')}}</button></div>
  </div>
  <div class="tools"><div class="states"><button v-for="k in ['ALL','GAPS','TODO','OPEN','VERIFIED']" :key="k" :aria-pressed="state===k" @click="state=k">{{t('op'+k)}}</button></div>
  <div class="find"><Glyph name="search"/><input type="search" :placeholder="t('opSearch')" :aria-label="t('opSearch')" v-model.trim="query"></div></div>
  <RouteGraph v-if="graph&&filtered.length" :rows="filtered" @choose="choose"/>
  <div v-else-if="filtered.length" class="scroll"><table><thead><tr><th v-for="k in ['routeScope','applications','agents','linkFinding','opTicket','opAction']" :key="k">{{t(k)}}</th></tr></thead>
   <tbody><tr v-for="r in filtered.slice(page*8,page*8+8)" :key="r.app_id+r.agent_id+r.scope">
    <td><b>{{r.scope}}</b></td><td>{{r.application}}</td><td>{{r.agent}}</td>
    <td><span class="pill" :class="r.finding">{{t('cov'+r.finding)}}</span></td>
    <td>{{r.state==='TODO'?'—':r.ticket||'—'}}</td>
    <td><button class="action" @click="choose(r)">{{t(r.state==='TODO'?'opClaim':r.state==='OPEN'&&r.finding==='VERIFIED'?'opClose':'opDetails')}} <Glyph name="arrow"/></button></td>
   </tr></tbody></table></div>
  <p v-else class="empty-state">{{t(rows.length?'opEmpty':'opStart')}} <button v-if="!rows.length" @click="$emit('inspect','')">{{t('gateway')}}</button></p>
  <div class="pager" v-if="!graph&&filtered.length>8"><button :disabled="!page" @click="page--">‹</button>{{page+1}} / {{Math.ceil(filtered.length/8)}}<button :disabled="(page+1)*8>=filtered.length" @click="page++">›</button></div>
 </section>
 <p class="note">{{t('covHint')}}</p>
 </template>
 <dialog ref="modal" @close="selected=undefined" aria-labelledby="op-detail">
  <form v-if="selected" @submit.prevent="submit">
   <h2 id="op-detail">{{selected.scope}}</h2>
   <p class="pill" :class="selected.finding">{{t('cov'+selected.finding)}}</p>
   <dl><dt>{{t('applications')}}</dt><dd>{{selected.application}} · {{selected.app_id}}</dd>
    <dt>{{t('agents')}}</dt><dd>{{selected.agent}} · {{selected.agent_id}}</dd>
    <dt>{{t('execMode')}}</dt><dd>{{selected.expected_mode?t(selected.expected_mode):'—'}}</dd>
    <dt>{{t('opExpires')}}</dt><dd>{{selected.valid_until?new Date(selected.valid_until).toLocaleString(locale):'—'}}</dd>
    <template v-if="selected.ticket"><dt>{{t('opLast')}}</dt><dd>{{selected.ticket}} · {{selected.assignee}}</dd></template>
   </dl>
   <label v-if="selected.state==='TODO'">{{t('opTicket')}}<input required pattern="[a-zA-Z0-9_.:\-]{1,128}" maxlength="128" v-model.trim="ticket"></label>
   <p v-if="selected.state==='OPEN'">{{t('opIndependent')}}</p>
   <p class="error" role="alert" v-if="message">{{message}}</p>
   <RouteHistory :route="selected" :api="api"/>
   <div class="buttons"><button type="button" @click="modal?.close()">{{t('close')}}</button>
    <button type="button" @click="$emit('inspect',selected.app_id)">{{t('gateway')}}</button>
    <button class="primary" v-if="selected.state==='TODO'||(selected.state==='OPEN'&&selected.finding==='VERIFIED')" :disabled="busy||failed||!!message">{{t(selected.state==='TODO'?'opClaim':'opClose')}}</button>
   </div>
  </form>
 </dialog>
</div>
</template>

<style scoped>
.view-switch{display:flex;justify-content:space-between;align-items:center;gap:10px;flex-wrap:wrap;margin-bottom:14px}
.view-switch h2{margin:0}
</style>
