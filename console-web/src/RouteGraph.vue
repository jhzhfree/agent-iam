<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {useI18n} from 'vue-i18n'
import Glyph from './Glyph.vue'
import type {Route} from './route'
const props=defineProps<{rows:Route[]}>()
defineEmits<{choose:[route:Route]}>()
const {t}=useI18n()
const focus=ref(''),agent=ref(''),page=ref(0)
const apps=computed(()=>Array.from(new Map(props.rows.map(r=>[r.app_id,r.application]))))
const current=computed(()=>props.rows.filter(r=>r.app_id===focus.value))
const agents=computed(()=>Array.from(new Map(current.value.map(r=>[r.agent_id,r.agent]))))
const routes=computed(()=>current.value.filter(r=>r.agent_id===agent.value))
const slice=computed(()=>routes.value.slice(page.value*4,page.value*4+4))
watch(apps,list=>{if(!list.some(([id])=>id===focus.value))focus.value=list[0]?.[0]||''},{immediate:true})
watch(agents,list=>{if(!list.some(([id])=>id===agent.value))agent.value=list[0]?.[0]||''},{immediate:true})
watch([focus,agent],()=>page.value=0)
watch(routes,list=>{if(page.value*4>=list.length)page.value=0})
</script>
<template>
<div class="graph" v-if="slice.length">
 <div class="nodes">
  <label class="node">
   <span><Glyph name="applications"/>{{t('applications')}} · {{apps.length}}</span>
   <select v-model="focus" :title="focus"><option v-for="[id,name] in apps" :key="id" :value="id">{{name}} · {{id.slice(0,6)}}</option></select>
  </label>
  <div class="line"></div>
  <label class="node agent-node">
   <span><Glyph name="agents"/>{{t('agents')}} · {{agents.length}}</span>
   <select v-model="agent" :title="agent"><option v-for="[id,name] in agents" :key="id" :value="id">{{name}} · {{id.slice(0,6)}}</option></select>
  </label>
  <svg class="links" viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true">
   <path v-for="(_,i) in slice" :key="i" :d="'M0 50 C50 50 48 '+(i+.5)*100/slice.length+' 100 '+(i+.5)*100/slice.length" vector-effect="non-scaling-stroke"/>
  </svg>
  <div class="leaves">
   <button v-for="r in slice" :key="r.scope" @click="$emit('choose',r)">
    <span><b>{{r.scope}}</b><small>{{r.expected_mode?t(r.expected_mode):'—'}}</small></span>
    <span class="pill" :class="r.finding">{{t('cov'+r.finding)}}</span>
    <Glyph name="arrow"/>
   </button>
  </div>
 </div>
 <div class="caption"><span>{{t('graphHint')}}</span>
  <div class="pager"><button :disabled="!page" :aria-label="t('graphPrev')" @click="page--">‹</button>
  {{page+1}} / {{Math.ceil(routes.length/4)}}<button :disabled="(page+1)*4>=routes.length" :aria-label="t('graphNext')" @click="page++">›</button></div>
 </div>
</div>
</template>
<style scoped>
.graph{margin-top:16px;border:1px solid #dde6ef;border-radius:12px;overflow:hidden;container-type:inline-size}
.nodes{display:grid;grid-template-columns:minmax(0,1fr) 6% minmax(0,1fr) 9% minmax(0,1.65fr);align-items:center;background:radial-gradient(#dce5ee 1px,transparent 1px) 0 0/16px 16px,#f7fafc;padding:22px}
.node,.leaves button{border:1px solid #c9d9ed;border-radius:12px;background:white;box-shadow:0 3px 8px #213c6010;min-width:0}
.node{padding:14px;gap:10px}
.node span{display:flex;align-items:center;gap:8px;color:#325dad;font-size:13px;font-weight:600}
.node select{width:100%;font-size:13px;padding:8px;background:#f3f7fe;border-color:transparent;text-overflow:ellipsis}
.agent-node{border-color:#8ad5c8}
.agent-node span{color:#077869}
.agent-node select{background:#edf9f6}
.line{height:2px;background:#79b8b2}
.links{width:100%;height:100%;stroke:#79b8b2;stroke-width:1.6;fill:none}
.leaves button{display:flex;width:100%;align-items:center;text-align:left;gap:8px;padding:10px 14px}
.leaves{display:grid;grid-auto-rows:1fr;gap:12px;padding:6px 0}
.leaves span:first-child{flex:1;min-width:0;overflow-wrap:anywhere}
.leaves small{display:block;color:#63758b;margin-top:4px}
.leaves svg{color:#078473;flex:none}
.caption{display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;padding:10px 16px;font-size:12px;color:#506480;gap:8px}
.pager{margin:0}
@container(max-width:760px){
 .nodes{display:flex;flex-direction:column;padding:14px}
 .line,.links{display:block;width:2px;height:18px;background:#79b8b2}
 .node,.leaves{width:100%}
 .node{padding:10px}
 .leaves{padding:0}
 .leaves button{flex-wrap:wrap;padding:10px}
 .leaves span:first-child{min-width:110px}
}
</style>
