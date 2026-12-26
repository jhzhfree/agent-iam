<script setup lang="ts">
import ConnectorProfile from './ConnectorProfile.vue'
import Connectors from './Connectors.vue'
import Releases from './Releases.vue'
import {computed,ref,onMounted} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{actor?:string,api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
defineEmits<{inspect:[id:string],bindings:[]}>()
const {t}=useI18n()
type Pair={app_id:string,agent_id:string,application:string,agent:string}
type Route={scope:string,enabled:boolean,require_dpop:boolean,required:boolean,finding:string,expected_mode:string}
type Binding={app_id:string,agent_id:string,local_subject:string,audience:string,owner_linked:boolean,scopes:string[],routes:Route[]}
const pairs=ref<Pair[]>([]),selection=ref(''),binding=ref<Binding>(),busy=ref(false),error=ref(''),step=ref(1)
const tenant=ref(''),spiffe=ref(''),verify=ref(''),scope=ref(''),mode=ref(''),endpoint=ref(''),target=ref(''),resource=ref(''),version=ref('1'),action=ref('read'),sensitive=ref(true),args=ref('{}')
const kind=computed(()=>scope.value.split(':')[1]),alias=computed(()=>scope.value.split(':')[2])
const textOnly=computed(()=>['llm','agent'].includes(kind.value))
const route=computed(()=>binding.value?.routes.find(r=>r.scope===scope.value))
const key=(p:Pair)=>p.app_id+'/'+p.agent_id
const auth=ref('bearer')
function restore(p:{endpoint:string,target:string,resource:string,auth:string}){
 resetRoute()
 auth.value=p.auth;endpoint.value=p.endpoint;target.value=p.target;resource.value=p.resource
 action.value='';args.value=''
}
function resetRoute(){
 auth.value='bearer'
 action.value=kind.value==='agent'?'write':'read'
 mode.value='';target.value='';resource.value='';endpoint.value='';args.value='{}';version.value='1';sensitive.value=true
}
function applyConnector(url:string,name:string,values:string,method:string){
 resetRoute()
 auth.value=method;endpoint.value=url;target.value=name;resource.value=alias.value;args.value=values
 action.value=''
}
function clear(){step.value=1;binding.value=undefined;scope.value='';resetRoute();error.value='';spiffe.value=''}
async function load(){
 if(busy.value)return
 clear();busy.value=true;selection.value='';pairs.value=[]
 try{pairs.value=await props.api('operations/workloads')}
 catch{error.value=t('error')}
 finally{busy.value=false}
}
async function resolve(){
 clear()
 const pair=pairs.value.find(p=>key(p)===selection.value)
 if(!pair)return
 busy.value=true
 try{binding.value=await props.api('operations/onboarding?app='+pair.app_id+'&agent='+pair.agent_id)}
 catch{error.value=t('obDenied')}
 finally{busy.value=false}
}
onMounted(load)
defineExpose({load})
function https(value:string){
 try{
  const url=new URL(value)
  return url.protocol==='https:'&&!!url.hostname&&!url.username&&!url.password&&!/[?#\\\s]/.test(value)
 }catch{return false}
}
const identityOK=computed(()=>binding.value&&/^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$/.test(tenant.value)&&/^spiffe:\/\/[a-zA-Z0-9.-]+\/[a-zA-Z0-9_.\/-]+$/.test(spiffe.value)&&https(verify.value)&&https(binding.value.audience))
const argumentsMap=computed(()=>{
 if(textOnly.value)return {}
 try{
  const obj=JSON.parse(args.value)
  if(!obj||Array.isArray(obj)||typeof obj!=='object')return null
  for(const [k,v] of Object.entries(obj)){
   if(!/^[a-zA-Z][a-zA-Z0-9_-]{0,63}$/.test(k)||/password|token|secret|api[_-]?key/i.test(k)||!Array.isArray(v)||!v.length||v.some(x=>typeof x!=='string'||!x.trim()))return null
  }
  return obj
 }catch{return null}
})
const operationOK=computed(()=>!!scope.value&&!!mode.value&&!!action.value&&https(endpoint.value)&&target.value&&resource.value&&version.value&&argumentsMap.value&&
 (kind.value!=='agent'||(/^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$/.test(target.value)&&target.value.toLowerCase()!==binding.value?.agent_id.toLowerCase())))
const options=computed(()=>binding.value?.scopes.filter(s=>!['ticket','passages'].includes(s.split(':')[2]))||[])
const checks=computed(()=>[
 ['obPolicy',!!route.value?.enabled],
 ['obOwner',mode.value==='autonomous'||!!binding.value?.owner_linked],
 ['obRecord',!!route.value?.required&&mode.value===route.value?.expected_mode],
 ['obEvidence',route.value?.finding==='VERIFIED'&&mode.value===route.value?.expected_mode]
] as const)
async function download(){
 const b=binding.value
 if(!b||!identityOK.value||!operationOK.value||busy.value)return
 busy.value=true;error.value=''
 try{
  const fresh:Binding=await props.api('operations/onboarding?app='+b.app_id+'&agent='+b.agent_id)
  if(JSON.stringify(fresh)!==JSON.stringify(b)){
   if(fresh.local_subject!==b.local_subject||fresh.audience!==b.audience||!fresh.scopes.includes(scope.value)){clear();selection.value='';error.value=t('obChanged');return}
   binding.value=fresh
  }
  const manifest={tenant_id:tenant.value,app_id:b.app_id,agent_id:b.agent_id,local_subject:b.local_subject,spiffe_id:spiffe.value,verify_url:verify.value,audience:b.audience,
   operations:[{kind:kind.value,auth:textOnly.value?undefined:auth.value,alias:alias.value,execution_mode:mode.value,endpoint:endpoint.value,target:target.value,resource:resource.value,action:action.value,version:version.value,sensitive:sensitive.value,arguments:argumentsMap.value}]}
  const url=URL.createObjectURL(new Blob([JSON.stringify(manifest,null,2)],{type:'application/json'}))
  const a=document.createElement('a');a.href=url;a.download='business-tools.json';a.click();setTimeout(()=>URL.revokeObjectURL(url),1000)
 }catch{error.value=t('obDenied')}
 finally{busy.value=false}
}
</script>
<template>
<div id="onboarding" :aria-busy="busy">
 <div class="ob-banner"><b>{{t('obTitle')}}</b><p>{{t('obHint')}}</p>
  <div class="steps"><span v-for="n in 3" :key="n" :aria-current="step===n?'step':undefined">{{n}} · {{t('obStep'+n)}}</span></div>
 </div>
 <section v-if="step===1">
  <label>{{t('obPair')}}<select id="obPair" v-model="selection" @change="resolve" :disabled="busy"><option value="">{{t('obChoose')}}</option>
   <option v-for="p in pairs" :key="key(p)" :value="key(p)">{{p.application}} → {{p.agent}} · {{p.app_id.slice(0,8)}} / {{p.agent_id.slice(0,8)}}</option>
  </select></label>
  <template v-if="binding">
   <p>{{binding.local_subject}} · {{binding.audience}}</p>
   <div class="fields">
    <label>{{t('obTenant')}}<input id="obTenant" v-model.trim="tenant" placeholder="acme"></label>
    <label>SPIFFE ID<input id="obSPIFFE" v-model.trim="spiffe" placeholder="spiffe://acme.local/orders"></label>
    <label>IAM · HTTPS<input id="obVerify" v-model.trim="verify" placeholder="https://iam.example.org/api/v1/verify"></label>
   </div><small>{{t('obTLS')}}</small>
  </template>
  <div class="ob-bar"><button @click="$emit('bindings')">{{t('bindings')}}</button><button class="primary" :disabled="!identityOK" @click="step=2">{{t('obNext')}} →</button></div>
 </section>
 <section v-else-if="step===2">
  <label>{{t('obRoute')}}<select id="obScope" v-model="scope" @change="resetRoute"><option value="">{{t('obChoose')}}</option><option v-for="s in options" :key="s">{{s}}</option></select></label>
  <p v-if="!options.length">{{t('obNoRoute')}}</p>
  <Connectors v-if="scope&&!textOnly" :key="scope" :scope="scope" @apply="applyConnector" @invalidate="resetRoute"/>
  <div class="modes"><label v-for="m in ['autonomous','on_behalf_of']" :key="m" :class="{chosen:mode===m}"><input type="radio" v-model="mode" :value="m">{{t('ob_'+m)}}<small>{{t('obHint_'+m)}}</small></label></div>
  <div class="fields">
   <label>{{t('obEndpoint')}}<input id="obEndpoint" v-model.trim="endpoint" placeholder="https://erp.example.org/orders"></label>
   <label>{{t('obTarget')}}<input id="obTarget" v-model.trim="target" placeholder="order-summary"></label>
   <label>{{t('obResource')}}<input id="obResource" v-model.trim="resource" placeholder="orders"></label>
   <label>{{t('obVersion')}}<input v-model.trim="version"></label>
   <label>{{t('obAction')}}<select id="obAction" :disabled="textOnly" v-model="action"><option disabled value="">—</option><option>read</option><option>write</option><option>delete</option></select></label>
   <label><input type="checkbox" v-model="sensitive"> {{t('obSensitive')}}</label>
  </div>
  <ConnectorProfile v-if="binding&&scope&&!textOnly" :key="scope" v-model="auth" :api="api" :path="'applications/'+binding.app_id+'/connectors/'+binding.agent_id+'/'+scope" :alias="alias" :endpoint="endpoint" :target="target" :resource="resource" @restore="restore"/>
  <label v-if="!textOnly">{{t('obArgs',{sample:'{"state":["open"]}',empty:'{}'})}}<textarea id="obArgs" v-model="args" maxlength="8192" rows="3"/></label>
  <p v-if="!argumentsMap" role="alert">{{t('obInvalid')}}</p>
  <small>{{t('obTLS')}}</small>
  <div class="ob-bar"><button @click="step=1">{{t('obBack')}}</button><button class="primary" :disabled="!operationOK" @click="step=3">{{t('obNext')}} →</button></div>
 </section>
 <section v-else-if="binding">
  <b>{{scope}} · {{t('ob_'+mode)}} {{textOnly?'':'· '+auth}}</b><p>{{binding.local_subject}} → {{target}} · {{action}} · {{resource}} / {{version}}</p>
  <div v-for="[k,ok] in checks" :key="k" class="check"><span>{{t(k)}}</span><b :class="{ok}">{{ok?t('obMatch'):t('obGap')}}</b></div>
  <p>{{t('obDraft')}}</p><code>go run ./cmd/register-tools &lt; business-tools.json &gt; bundle.json</code>
  <div class="ob-bar"><button :disabled="busy" @click="step=2">{{t('obBack')}}</button><button @click="$emit('inspect',binding.app_id)">{{t('obInspect')}}</button><button id="obExport" class="primary" :disabled="busy" @click="download">{{t('obExport')}}</button></div>
 </section>
 <Releases v-if="binding && step===1" :key="selection" :binding="binding" :api="api" :actor="actor"/>
 <p role="alert" v-if="error">{{error}}</p>
</div>
</template>
<style scoped>
#onboarding{max-width:1060px;overflow-wrap:anywhere}
.ob-banner{padding:24px;color:white;background:linear-gradient(115deg,#142d48,#09655e);border-radius:16px}
.ob-banner b{font-size:20px}.ob-banner p{color:#cfe6ee}
.steps,.ob-bar,.check{display:flex;gap:12px;align-items:center;justify-content:space-between;flex-wrap:wrap}
.steps{margin-top:22px}.steps span{flex:1;padding-top:10px;border-top:3px solid #ffffff3d;color:#c2d7e2}
.steps [aria-current]{border-color:#5be4c0;color:white;font-weight:700}
section{background:white;border:1px solid #dce5ef;border-radius:16px;padding:24px;margin-top:18px}
.fields,.modes{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:16px;margin:18px 0}
#onboarding label{display:block;font-weight:600;color:#23415e;align-self:center}
#onboarding :is(select,input:not([type=radio],[type=checkbox]),textarea){display:block;width:100%;min-width:0;padding:11px;border:1px solid #cad7e1;border-radius:8px;margin-top:7px;font:inherit;font-weight:400}
.modes label{border:1px solid #d3dfe8;padding:16px;border-radius:10px;cursor:pointer}
.modes .chosen{background:#e9faf5;border-color:#118978}
#onboarding small{display:block;color:#566983;font-weight:400;margin-top:8px;line-height:1.6}
.ob-bar{margin-top:22px}.check{border-bottom:1px solid #e3ebf2;padding:16px 0}.check b{color:#a45510}.check .ok{color:#087568}
#onboarding code{white-space:pre-wrap;display:block;background:#edf4fa;padding:14px;border-radius:8px}
@media(max-width:730px){.fields,.modes{grid-template-columns:minmax(0,1fr)}section,.ob-banner{padding:16px}.steps{font-size:12px}}
</style>
