<script setup lang="ts">
import EnterpriseScope from './EnterpriseScope.vue'
const enterprise=ref(false)
import Certification from './Certification.vue'
const reviews=ref(false),panel=ref<{load:()=>Promise<void>}>()
import {computed,onMounted,onUnmounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
defineEmits<{inspect:[id:string],manage:[tab:string]}>()
const {t}=useI18n()
type Row={app_id:string,agent_id:string,application:string,agent:string,kind:string,scope:string,mode:string,finding:string,issue:boolean,linked:boolean,active:boolean,policy_enabled:boolean,declared:boolean}
const data=ref<{items:Row[],total:number,summary:Record<string,number>}>()
const stats=computed(()=>data.value?.summary)
const rate=computed(()=>stats.value?.required?Math.floor(100*stats.value.verified/stats.value.required):0)
const q=ref(''),kind=ref(''),issues=ref(false),page=ref(1),busy=ref(false),error=ref(false)
let sequence=0,timer:number
async function load(){
 clearTimeout(timer)
 const id=++sequence
 busy.value=true;error.value=false
 try{
  const response=await props.api('assets?'+new URLSearchParams({q:q.value.trim(),kind:kind.value,issues:String(issues.value),page:String(page.value)}))
  if(id===sequence)data.value=response
 }catch{if(id===sequence){data.value=undefined;error.value=true}}
 finally{if(id===sequence)busy.value=false}
}
function reset(delay=0){
 sequence++;busy.value=true;page.value=1;clearTimeout(timer)
 timer=window.setTimeout(load,delay)
}
onMounted(load)
onUnmounted(()=>clearTimeout(timer))
defineExpose({load:()=>enterprise.value||reviews.value?panel.value?.load():load()})
</script>
<template>
<div id="asset-center" :aria-busy="busy">
 <button :aria-pressed="enterprise" @click="enterprise=!enterprise;reviews=false;if(!enterprise)load()">{{t(enterprise?'crBack':'ecTitle')}}</button>
 <button v-if="!enterprise" :aria-pressed="reviews" @click="reviews=!reviews;if(!reviews)load()">{{t(reviews?'crBack':'crOpen')}}</button>
 <EnterpriseScope v-if="enterprise" ref="panel" :api="api" @inspect="id=>$emit('inspect',id)"/>
 <Certification v-else-if="reviews" ref="panel" :api="api" @inspect="id=>$emit('inspect',id)"/>
 <template v-else>
 <div class="overview" v-if="stats">
  <div class="score" :style="{background:'conic-gradient(#48ebbf '+rate+'%,#ffffff26 0)'}"><b>{{stats.required?rate+'%':'—'}}</b></div>
  <div><b>{{t('acRate')}}</b><div>{{stats.verified}} / {{stats.required}}</div></div>
  <div v-for="key in ['applications','agents','bindings','routes','issues']" :key="key" class="metric">
   <strong>{{stats[key]}}</strong>{{t('ac'+key)}}
  </div>
 </div>
 <p>{{t('acHint')}}</p>
 <div class="controls">
  <input type="search" maxlength="128" :aria-label="t('acSearch')" :placeholder="t('acSearch')" v-model="q" @input="reset(250)">
  <select v-model="kind" :aria-label="t('acAll')" @change="reset()"><option value="">{{t('acAll')}}</option><option v-for="k in ['application','identity','binding','llm','mcp','api','agent']" :key="k" :value="k">{{t('ac'+k)}}</option></select>
  <button :aria-pressed="issues" @click="issues=!issues;reset()">{{t('acOnly')}}</button>
 </div>
 <p v-if="error" role="alert">{{t('error')}}</p>
 <template v-if="data">
 <div class="list" :inert="busy">
  <div class="entry" v-for="r in data.items" :key="[r.kind,r.app_id,r.agent_id,r.scope].join('/')">
   <b class="kind">{{t('ac'+r.kind)}}</b>
   <details><summary>{{r.scope||r.application||r.agent}}</summary><small>{{r.app_id}} {{r.agent_id}}</small></details>
   <span>{{[r.application,r.agent].filter(Boolean).join(' → ')}}<small v-if="r.mode">{{t('ob_'+r.mode)}}</small></span>
   <div class="flags" :class="{issue:r.issue}">
    <b v-if="r.finding">{{t('cov'+r.finding)}}</b>
    <b v-else-if="r.active">{{t('acActive')}}</b>
    <small v-if="!r.active">{{t('acDisabled')}}</small>
    <small v-if="r.scope&&!r.policy_enabled">{{t('acPolicy')}}</small>
    <small v-if="r.scope&&r.agent_id&&!r.declared">{{t('acScope')}}</small>
    <small v-if="r.mode==='on_behalf_of'&&!r.linked">{{t('acOwner')}}</small>
   </div>
   <button v-if="r.scope" @click="$emit('inspect',r.app_id)">{{t('acInspect')}} →</button>
   <button v-else @click="$emit('manage',r.kind==='identity'?'agents':r.kind+'s')">{{t('acManage')}} →</button>
  </div>
  <p v-if="!data.items.length">{{t('empty')}}</p>
 </div>
 <div class="pages"><span>{{data.total}} {{t('acCount')}}</span>
 <button :disabled="busy||page===1" @click="page--;load()">{{t('acPrev')}}</button>{{page}}
 <button :disabled="busy||page*25>=data.total" @click="page++;load()">{{t('acNext')}}</button></div>
 </template>
 </template>
</div>
</template>
<style scoped>
.overview,.controls,.pages{display:flex;align-items:center;gap:14px;flex-wrap:wrap}
.overview{background:linear-gradient(115deg,#112844,#07635f);color:white;padding:24px;border-radius:17px;line-height:1.7}
.score,.score b{display:grid;place-items:center;border-radius:50%}.score{width:82px;height:82px}.score b{width:70px;height:70px;background:#14334b;font-size:21px}
.metric{flex:1;text-align:center;min-width:76px;color:#cbe9e9;font-size:13px;border-left:1px solid #ffffff26}
.metric strong{display:block;color:white;font-size:26px}.metric:last-child strong{color:#ffda97}
p,.pages,small{font-size:13px;color:#52667c}small{display:block;margin-top:5px}
.controls input{flex:2;min-width:195px}.controls select{width:auto;flex:1;min-width:135px}
button[aria-pressed=true]{background:#056b5d;color:white}
.list{margin:16px 0;background:white;border-radius:15px;border:1px solid #dde6ee}
.list[inert]{opacity:.6}.list p{padding:18px}
.entry{display:grid;align-items:center;gap:15px;padding:17px;grid-template-columns:105px 1.1fr 1fr 1fr auto;overflow-wrap:anywhere;font-size:14px}
.entry+.entry{border-top:1px solid #edf0f5}
.kind{background:#edf4fd;color:#23508b;border-radius:7px;padding:7px;font-size:12px;text-align:center}
summary{cursor:pointer;font-weight:600}
.flags{color:#067261;font-size:13px}.flags.issue,.flags.issue small{color:#9e5010}
.pages span{margin-right:auto}
@media(max-width:980px){.entry{grid-template-columns:1fr 1fr}.entry button{grid-column:2}.metric{min-width:24%}}
@media(max-width:520px){.overview{padding:16px;display:grid;grid-template-columns:repeat(6,minmax(0,1fr));gap:10px}.score{grid-column:span 2}.overview>div:nth-child(2){grid-column:span 4}.metric{grid-column:span 2;border:0}.metric:nth-last-child(-n+2){grid-column:span 3}.entry{gap:12px;grid-template-columns:1fr}.entry button{grid-column:1}.kind{justify-self:start}.pages{gap:7px}}
</style>
