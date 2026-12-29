<script setup lang="ts">
import Inbox from './Inbox.vue'
import type {Route} from './route'
import { suiteFor } from './suite'
const suite = suiteFor('iam')

import Assets from './Assets.vue'
import Onboarding from './Onboarding.vue'
import Revocations from './Revocations.vue'
import Operations from './Operations.vue'
import Glyph from './Glyph.vue'
const target=ref('')
import DirectorySources from './DirectorySources.vue'
import IdentityEvents from './IdentityEvents.vue'
import GatewayAccess from './GatewayAccess.vue'
import {computed,onMounted,ref,watch} from 'vue';import {useI18n} from 'vue-i18n';import type Keycloak from 'keycloak-js';
const policyView=ref<{load:()=>Promise<void>}|null>(null);const origin=window.location.origin;const props=defineProps<{kc:Keycloak}>();const {t,locale}=useI18n();const tabs=['operations','inbox','assets','onboarding','revocations','agents','applications','bindings','keys','enrollments','gateway','sources','identity','audit'];const tab=ref('operations');const rows=ref<Record<string,any>[]>([]),agents=ref<Record<string,any>[]>([]),apps=ref<Record<string,any>[]>([]);const error=ref(''),notice=ref(''),once=ref(''),busy=ref(false);const form=ref({name:'',mode:'DPOP',resource:'',agent_id:'',app_id:'',local_subject:'',scopes:'bastion:asset:read'});
const selectedReview=ref('')
const selectedRoute=ref<Route>()
function jumpReview(id:string){selectedReview.value=id;tab.value='revocations'}
function jumpRoute(route:Route){selectedRoute.value=route;tab.value='operations'}
watch(tab,value=>{
 if(value!=='revocations')selectedReview.value=''
 if(value!=='operations')selectedRoute.value=undefined
})
const path=(n:string)=>n==='keys'?'api-keys':n;
async function api(p:string,method='GET',body?:unknown){await props.kc.updateToken(30);const r=await fetch('/api/v1/admin/'+p,{method,headers:{Authorization:'Bearer '+props.kc.token,'Content-Type':'application/json','Accept-Language':locale.value},body:body===undefined?undefined:JSON.stringify(body)});if(!r.ok)throw Error(String(r.status));return r.json()}
async function refresh(){error.value='';try{if(tab.value==='inbox'||tab.value==='operations'||tab.value==='assets'||tab.value==='onboarding'||tab.value==='revocations'){await policyView.value?.load();return}if(['gateway','sources','identity'].includes(tab.value))await policyView.value?.load();rows.value=['gateway','sources','identity'].includes(tab.value)?[]:await api(path(tab.value));agents.value=tab.value==='agents'?rows.value:await api('agents');apps.value=tab.value==='applications'?rows.value:await api('applications')}catch(e){error.value=t('error')+' ('+(e as Error).message+')'}}
watch(tab,()=>{once.value='';notice.value='';refresh()});watch(locale,v=>{localStorage.setItem('locale',v);document.documentElement.lang=v});onMounted(refresh);
const columns=computed(()=>rows.value.length?Object.keys(rows.value[0]):[]);
async function submit(){if(busy.value)return;busy.value=true;error.value='';once.value='';notice.value='';try{const f=form.value;let result:any;if(tab.value==='agents')result=await api('agents','POST',{name:f.name,mode:f.mode});else if(tab.value==='applications')result=await api('applications','POST',{name:f.name,mode:f.mode,resource:f.resource});else if(tab.value==='bindings')result=await api(`agents/${f.agent_id}/bindings/${f.app_id}`,'PUT',{local_subject:f.local_subject,scopes:f.scopes});else if(tab.value==='keys'||tab.value==='enrollments')result=await api(path(tab.value),'POST',{agent_id:f.agent_id,app_id:f.app_id,scopes:f.scopes});else return;once.value=result.verifier_secret||result.api_key||result.enrollment_code||'';notice.value=t('success');await refresh()}catch(e){error.value=t('error')+' ('+(e as Error).message+')'}finally{busy.value=false}}
async function change(r:any){if(!confirm(t('confirm')))return;try{const result=['agents','applications'].includes(tab.value)?await api(path(tab.value)+'/'+r.id,'PATCH',{enabled:!r.enabled}):tab.value==='bindings'?await api(`agents/${r.agent_id}/bindings/${r.app_id}`,'DELETE'):await api(path(tab.value)+'/'+r.id,'DELETE');if(result.keycloak_sync==='FAILED')notice.value=t('syncFailed');await refresh()}catch(e){error.value=t('error')+' ('+(e as Error).message+')'}}
async function revokeAll(id:string,linked=false,resend=false){
 notice.value='';error.value=''
 const reference=linked?prompt(t('referencePrompt'))?.trim():undefined
 if(linked&&!reference)return
 if(reference&&(!reference.startsWith(id+'/')||!/^[0-9a-f-]+\/[A-Za-z0-9][A-Za-z0-9._-]{0,127}\/[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}$/.test(reference))){
  error.value=t('invalidReference');return
 }
 if(resend){
  if(!confirm(t('confirmResend')+' '+reference))return
  try{
   const r=await api('agents/'+id+'/revocation-receipt','POST',{reference})
   notice.value=t('receiptOK')+(r.keycloak_sync==='FAILED'?' '+t('syncFailed'):'')
  }catch{error.value=t('receiptError')}
  return
 }
 if(!confirm(t('confirmRevoke')+' '+(reference||id)))return
 try{
  const result=await api('agents/'+id+'/revoke-credentials','POST',reference?{reference}:undefined)
  notice.value=t('rv_submitted')+' · '+result.id
  await refresh()
 }
 catch{error.value=t('rv_failed')}
}
async function lease(row:any){
 const until=prompt(t('enterLease'),row.valid_until||'')
 if(!until)return
 if(!/(Z|[+-]\d\d:\d\d)$/.test(until)||!(Date.parse(until)>Date.now())){error.value=t('enterLease');return}
 try{await api('agents/'+row.agent_id+'/bindings/'+row.app_id+'/lease','PUT',{valid_until:new Date(until).toISOString()});await refresh()}
 catch{error.value=t('error')}
}
function display(key:string,value:any){if(value===null||value===undefined)return '—';if(typeof value==='boolean')return t(String(value));if(key.endsWith('_at')&&typeof value==='string')return new Date(value).toLocaleString(locale.value);if(['mode','status','event_type'].includes(key))return t(value);return String(value)}
</script>
<template>
<div class="shell">
 <aside>
  <div class="brand"><svg width="34" height="38" viewBox="0 0 34 38" fill="none"><path d="M17 2 32 9v11Q31 29 17 36 3 29 2 20V9Z" fill="#39dac0"/><path d="M9 24 17 10l8 14M13 20h8" stroke="#102539" stroke-width="3.4" stroke-linejoin="round"/></svg>Agent IAM</div>
  <nav><template v-for="x in tabs" :key="x">
   <small v-if="['operations','agents','gateway'].includes(x)">{{t('group_'+x)}}</small>
   <button :aria-current="tab===x?'page':undefined" :class="{active:tab===x}" @click="target='';tab=x"><Glyph :name="x"/>{{t(x)}}</button>
  </template></nav>
  <div class="foot"><Glyph name="gateway"/>IAM · V5.8</div>
 </aside>
 <div class="work">
  <header><span>{{t('overview')}}　/　<b>{{t(tab)}}</b></span>
   <div class="header-actions"><button v-if="suite.enabled" class="suite-launch" type="button" aria-haspopup="dialog" :aria-label="locale==='en-US' ? 'Switch platform' : '切换平台'" :title="locale==='en-US' ? 'Switch platform' : '切换平台'" @click="suite.open(locale==='en-US')"></button>
<select v-model="locale" :aria-label="t('language')"><option value="en-US">English</option><option value="zh-CN">简体中文</option></select>
    <span class="avatar">{{String(kc.tokenParsed?.preferred_username||'A')[0].toUpperCase()}}</span>
    <button :title="t('logout')" :aria-label="t('logout')" @click="kc.logout({redirectUri:origin})"><Glyph name="logout"/></button>
   </div>
  </header>
  <main><div class="heading"><h1>{{t(tab)}}</h1><button @click="refresh"><Glyph name="refresh"/>{{t('refresh')}}</button></div>
   <Inbox v-if="tab==='inbox'" ref="policyView" :api="api" @review="jumpReview" @route="jumpRoute"/>
   <Operations :initial-route="selectedRoute" @reviews="tab='revocations'" v-else-if="tab==='operations'" ref="policyView" :api="api" @inspect="id=>{target=id;tab='gateway'}"/>
   <Assets v-else-if="tab==='assets'" ref="policyView" :api="api" @inspect="id=>{target=id;tab='gateway'}" @manage="x=>tab=x"/>
   <Onboarding :actor="props.kc.tokenParsed?.sub" v-else-if="tab==='onboarding'" ref="policyView" :api="api" @bindings="tab='bindings'" @inspect="id=>{target=id;tab='gateway'}"/>
   <Revocations :initial-id="selectedReview" v-else-if="tab==='revocations'" ref="policyView" :api="api"/>
   <GatewayAccess ref="policyView" v-else-if="tab==='gateway'" :initial="target" :apps="apps" :api="api"/>
<DirectorySources v-else-if="tab==='sources'" ref="policyView" :api="api"/><IdentityEvents v-else-if="tab==='identity'" ref="policyView" :api="api"/><form v-else-if="tab!=='audit'" @submit.prevent="submit"><div v-if="tab==='agents'||tab==='applications'" class="fields"><label>{{t('name')}}<input v-model="form.name" required maxlength="128"></label><label>{{t('mode')}}<select v-model="form.mode"><option v-for="m in ['API_KEY','DPOP','BOTH']" :value="m">{{t(m)}}</option></select></label><label v-if="tab==='applications'">{{t('resource')}}<input v-model="form.resource" required type="url" placeholder="http://localhost:8090/mcp"></label></div><div v-else class="fields"><label>{{t('agent_id')}}<select v-model="form.agent_id" required><option value="" disabled>—</option><option v-for="a in agents" :value="a.id">{{a.name}}</option></select></label><label>{{t('app_id')}}<select v-model="form.app_id" required><option value="" disabled>—</option><option v-for="a in apps" :value="a.id">{{a.name}}</option></select></label><label v-if="tab==='bindings'">{{t('local_subject')}}<input required v-model="form.local_subject"></label><label v-if="tab!=='enrollments'">{{t('scopes')}}<input required v-model="form.scopes" :placeholder="t('scopeHelp')"></label></div><p v-if="tab==='bindings'" class="hint">{{t('bindingHelp')}}</p><button class="primary" :disabled="busy">{{t(tab==='bindings'?'save':tab==='keys'||tab==='enrollments'?'issue':'create')}}</button></form><p v-if="error" role="alert" class="error">{{error}}</p><p v-if="notice" role="status">{{notice}}</p><section v-if="once" class="secret"><p>{{t('secret')}}</p><code>{{once}}</code><button @click="once=''">{{t('close')}}</button></section><section v-if="tab!=='operations'&&tab!=='inbox'&&tab!=='assets'&&tab!=='onboarding'&&tab!=='revocations'&&tab!=='gateway'&&tab!=='identity'&&tab!=='sources'" class="table"><table v-if="rows.length"><thead><tr><th v-for="k in columns">{{t(k)}}</th><th v-if="['agents','applications','bindings','keys','enrollments'].includes(tab)"></th></tr></thead><tbody><tr v-for="(r,i) in rows" :key="r.id||i"><td v-for="k in columns">{{display(k,r[k])}}</td><td v-if="['agents','applications','bindings','keys','enrollments'].includes(tab)"><button v-if="tab==='agents'" @click="revokeAll(r.id)">{{t('revokeAll')}}</button><button v-if="tab==='agents'" @click="revokeAll(r.id,true)">{{t('linkedRevoke')}}</button><button v-if="tab==='agents'" @click="revokeAll(r.id,true,true)">{{t('resendReceipt')}}</button><button v-if="tab==='bindings'&&r.enabled" @click="lease(r)">{{t('lease')}}</button><button @click="change(r)">{{t(['agents','applications'].includes(tab)?(r.enabled?'disable':'enable'):'revoke')}}</button></td></tr></tbody></table><p v-else>{{t('empty')}}</p></section></main></div></div></template>
