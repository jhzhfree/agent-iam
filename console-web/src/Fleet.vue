<script setup lang="ts">
import {computed,onMounted,onUnmounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const {t,locale}=useI18n()
const props=defineProps<{path:string,revision:number,api:(path:string)=>Promise<any>}>()
type Node={name:string,status:string,actual:string|null,ack:number|null}
type Report={ttl:number,state:string,matched:number,baseline?:{revision:number,expected_hash:string,finding:string},snapshot?:{nodes:Node[],pending:boolean,sampled:number}}
const report=ref<Report>(),filter=ref(false),clock=ref(0)
let timer:number,expiry:number,busy=false
async function load(){
 if(busy)return
 busy=true
 const start=Date.now()
 try{
  const data:Report=await props.api(props.path)
  clearTimeout(expiry)
  report.value=data
  clock.value=start
  if(data.state==='CURRENT')expiry=window.setTimeout(()=>{
   report.value={...data,state:'EXPIRED',matched:0}
  },Math.max(0,data.ttl*1000-(Date.now()-start)))
 }
 catch{clearTimeout(expiry);report.value={ttl:0,state:'ERROR',matched:0}}
 finally{busy=false}
}
onMounted(()=>{
 load()
 timer=window.setInterval(()=>{
  if(Date.now()-clock.value>=20000)report.value=undefined
  load()
 },5000)
})
onUnmounted(()=>{clearInterval(timer);clearTimeout(expiry)})
const snap=computed(()=>report.value?.snapshot)
const current=computed(()=>report.value?.state==='CURRENT')
const state=(n:Node)=>!current.value?'EXPIRED':n.status!=='READY'?n.status:n.actual===report.value?.baseline?.expected_hash?'READY':'DRIFT'
const nodes=computed(()=>snap.value?.nodes.filter(n=>!filter.value||state(n)!=='READY'))
const at=(seconds:number)=>new Date(seconds*1000).toLocaleTimeString(locale.value)
</script>
<template>
<div class="fleet">
 <div class="top"><b>{{t('ftTitle')}}</b><small>{{snap?at(snap.sampled):'—'}} · {{t('ftInterval')}}</small></div>
 <template v-if="snap && report?.baseline">
 <div class="metric"><strong>{{report.matched}} / {{snap.nodes.length}}</strong> {{t('ftMatch')}} · v{{report.baseline.revision}}</div>
 <progress :value="report.matched" :max="snap.nodes.length" :aria-label="t('ftMatch')"/>
 <div class="top"><span>{{t('ftEvidence')}} · {{t('cov'+report.baseline.finding)}}</span>
 <button type="button" :aria-pressed="filter" @click="filter=!filter">{{t(filter?'ftAll':'ftIssues')}}</button></div>
 <p v-if="report.baseline.revision!==revision">{{t('ftChanged')}}</p>
 <p v-if="!current">{{t('ftEXPIRED')}}</p>
 <p v-else-if="snap.pending">{{t('ftJournal')}}</p>
 <details v-for="n in nodes" :key="n.name">
 <summary><b>{{n.name}}</b><span :class="{ok:state(n)==='READY'}">{{t('ft'+state(n))}}</span></summary>
 <div>{{t('ftAck')}} · {{n.ack?at(n.ack):'—'}}</div>
 <div>{{t('ftActual')}}<code>{{n.actual||'—'}}</code></div>
 <div>{{t('ftExpected')}}<code>{{report.baseline.expected_hash||'—'}}</code></div>
 </details>
 <small v-if="!nodes?.length">{{t('ftNone')}}</small>
 </template>
 <p v-else>{{t('ft'+(report?.state||'Loading'))}}</p>
</div>
</template>
<style scoped>
.fleet{background:linear-gradient(120deg,#102943,#07565b);color:white;padding:22px;border-radius:15px;margin:16px 0;font-size:14px;overflow-wrap:anywhere}
.fleet .top,.fleet summary{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap}
.fleet small,.fleet .top>span{color:#c6e9e6!important;font-size:12px}
.metric{margin-top:16px;color:#bfe9e5}
.metric strong{font-size:28px;color:white;margin-right:6px}
.fleet progress{width:100%;accent-color:#39dfbc;height:10px;margin:12px 0}
.fleet button{color:#ddfff4;background:#ffffff14;border:1px solid #ffffff55;font-size:12px}
.fleet details{margin-top:10px;padding:12px;background:#ffffff10;border:1px solid #ffffff27;border-radius:9px}
.fleet summary{cursor:pointer}
summary b:before{content:'›';margin-right:9px}
details[open] summary b:before{content:'⌄'}
summary span{color:#ffda9c}
summary span.ok{color:#74ffda}
details div{margin-top:10px;color:#d4e5fa;font-size:12px}
.fleet code{display:block;background:#0b2439;color:#c7f8ef;padding:9px 12px;border-radius:7px;margin-top:5px;white-space:pre-wrap;overflow-wrap:anywhere}
.fleet p{color:#ffe1a1;margin-bottom:0}
</style>
