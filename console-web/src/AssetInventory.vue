<script setup lang="ts">
import ScopeReview from './ScopeReview.vue'
import WorkflowInventory from './WorkflowInventory.vue'
import {computed,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{app:string;api:(path:string)=>Promise<any>}>()
const {t}=useI18n()
type Row={agent:string;scope:string;sources:string[];issues:string[];execution_mode:string|null;route_hash:string|null;required:boolean;verified:boolean}
const emptyAgents=ref(0)
const edges=ref<InstanceType<typeof WorkflowInventory>['$props']['edges']>([])
const rows=ref<Row[]>([]), selected=ref<Row[]>([])
const query=ref(''), filter=ref('all'), ticket=ref(''), status=ref(''), filename=ref('')
const counts=computed(()=>{
 const required=rows.value.filter(r=>r.required).length
 const verified=rows.value.filter(r=>r.verified).length
 return [rows.value.length, rows.value.filter(r=>r.issues.length).length,required?Math.floor(1000*verified/required)/10+'%':'—',selected.value.length]
})
const eligible=(r:Row)=>!r.required && !!r.route_hash && r.issues.length===1 && r.issues[0]==='UNMANAGED'
const visible=computed(()=>rows.value.filter(r=>
 (filter.value==='all'||(filter.value==='gaps'&&r.issues.length)||(filter.value==='eligible'&&eligible(r))||
 (filter.value==='picked'&&selected.value.includes(r))) &&
 [r.agent,r.scope,...r.sources,...r.issues].join(' ').toLowerCase().includes(query.value.toLowerCase())))
const strings=(v:unknown)=>Array.isArray(v)&&v.every(s=>typeof s==='string'&&s.length>0)
async function load(e:Event){
 const input=e.target as HTMLInputElement
 const file=input.files?.[0]
 if(!file)return
 input.value=''
 edges.value=[];rows.value=[];selected.value=[];query.value='';ticket.value='';filter.value='all';filename.value=''
 status.value='readingAssets'
 try{
  if(file.size>8388608)throw Error()
  const report=JSON.parse(await file.text())
  if(!Array.isArray(report.workloads))throw Error()
  let empty=0
  const next:Row[]=[], agents=new Set<string>()
  for(const w of report.workloads){
   if(w.app!==props.app)continue
   if(typeof w.agent!=='string'||!/^([a-f0-9]{8}-)([a-f0-9]{4}-){3}[a-f0-9]{12}$/.test(w.agent)||
      agents.has(w.agent)||!Array.isArray(w.rows)||!strings(w.unmapped))throw Error()
   agents.add(w.agent)
   if(!w.rows.length)empty++
   const seen=new Set<string>()
   for(const r of w.rows){
    if(typeof r.scope!=='string'||!/^proxy:(api|llm|agent|mcp):[a-z][a-z0-9_-]{0,62}$/.test(r.scope)||
       seen.has(r.scope)||!strings(r.sources)||!strings(r.issues)||typeof r.required!=='boolean'||
       typeof r.verified!=='boolean'||(r.verified&&!r.required)||
       (r.route_hash===null ? r.execution_mode!==null||!r.issues.includes('NOT_VISIBLE') :
        typeof r.route_hash!=='string'||!/^[a-f0-9]{64}$/.test(r.route_hash)||!['autonomous','on_behalf_of'].includes(r.execution_mode)))throw Error()
    seen.add(r.scope)
    next.push({...r,agent:w.agent})
   }
   for(const source of w.unmapped)next.push({agent:w.agent,scope:'',sources:[source],issues:['UNMAPPED'],required:false,verified:false,execution_mode:null,route_hash:null})
  }
  if(!agents.size){status.value='wrongAssets';return}
  const links=report.workflow_links??[]
  if(!Array.isArray(links))throw Error()
  const local=links.filter(e=>e.app===props.app)
  const ids=new Set<string>()
  for(const e of local){
   if((e.instance!==undefined&&(typeof e.instance!=='string'||!/^[a-zA-Z0-9_-]{0,64}$/.test(e.instance)))||!Number.isSafeInteger(e.user)||typeof e.enabled!=='boolean'||!strings(e.issues)||
      ![e.id,e.octop,e.agent,e.scope,e.cron,e.server].every(v=>typeof v==='string')||
      !/^[a-f0-9]{64}$/.test(e.id)||ids.has(e.id))throw Error()
   ids.add(e.id)
  }
  edges.value=local.map(({instance,user,enabled,issues,id,octop,agent,scope,cron,server})=>
   ({instance,user,enabled,issues,id,octop,agent,scope,cron,server}))
  emptyAgents.value=empty
  filename.value=file.name;rows.value=next;status.value=next.length?'':'noAssets'
 }catch{status.value='invalidAssets'}
}
function download(){
 if(!selected.value.length||!valid.value||!confirm(t('confirmAssets',{n:selected.value.length,ref:ticket.value})))return
 const entries=selected.value.map(r=>({app:props.app,agent:r.agent,scope:r.scope,execution_mode:r.execution_mode,route_hash:r.route_hash,reference:ticket.value}))
 const url=URL.createObjectURL(new Blob([JSON.stringify({version:1,entries},null,2)],{type:'application/json'}))
 const a=document.createElement('a')
 a.href=url;a.download='inventory-plan.json';a.click()
 setTimeout(()=>URL.revokeObjectURL(url),1000)
}
const valid=computed(()=>/^[a-zA-Z0-9_.:-]{1,128}$/.test(ticket.value))
</script>
<template>
 <section id="inventory">
  <h2>{{t('assetTitle')}}</h2>
  <p>{{t('assetHelp')}}</p>
  <label>{{t('assetFile')}} <input type="file" accept=".json" :disabled="status==='readingAssets'" @change="load"></label>
  <p role="status" v-if="status">{{t(status)}}</p>
  <WorkflowInventory v-if="edges.length" :app="app" :edges="edges" />
  <template v-if="rows.length">
   <p>{{filename}} · {{app}}</p>
   <ScopeReview :app="app" :api="api" :rows="rows" :empty="emptyAgents" :workflow-gaps="edges.filter(e=>e.issues.length).length" :ticket="ticket" />
   <div class="metrics"><div v-for="(label,i) in ['assetTotal','assetIssues','assetRate','assetPicked']" :key="label">
    {{t(label)}}<strong>{{counts[i]}}</strong></div></div>
   <div class="fields">
    <label>{{t('assetSearch')}}<input v-model.trim="query" type="search"></label>
    <label>{{t('assetFilter')}}<select v-model="filter"><option v-for="v in ['all','gaps','eligible','picked']" :value="v" :key="v">{{t('assets_'+v)}}</option></select></label>
    <label>{{t('covRef')}}<input v-model.trim="ticket" maxlength="128"></label>
   </div>
   <button :disabled="!valid||!selected.length" @click="download">{{t('assetExport',{n:selected.length})}}</button>
   <button @click="selected=[]">{{t('assetClear')}}</button>
   <p v-if="!visible.length">{{t('noAssets')}}</p>
   <div v-else class="table"><table><thead><tr><th v-for="k in ['assetPicked','agent_id','assetSource','routeScope','execMode','linkFinding']" :key="k">{{t(k)}}</th></tr></thead>
    <tbody><tr v-for="(r,i) in visible" :key="i">
     <td><input v-if="eligible(r)" type="checkbox" :aria-label="r.agent+' '+r.scope" v-model="selected" :value="r"></td>
     <td>{{r.agent}}</td><td>{{r.sources.join(', ')||'—'}}</td>
     <td>{{r.scope||'—'}}<details v-if="r.route_hash"><summary>{{t('routeHash')}}</summary>{{r.route_hash}}</details></td>
     <td>{{r.execution_mode?t(r.execution_mode):'—'}}</td><td :class="{error:r.issues.length}">{{r.issues.join(' · ')||'OK'}}</td>
    </tr></tbody></table></div>
  </template>
 </section>
</template>
<style scoped>
.metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:10px;margin:16px 0}
.metrics div{background:#edf5f6;color:#245362;padding:14px;border-radius:8px}
strong{display:block;font-size:24px;margin-top:6px}
td{overflow-wrap:anywhere;max-width:240px}
summary{cursor:pointer;color:#146679}
</style>
