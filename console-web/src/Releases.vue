<script setup lang="ts">
import Fleet from './Fleet.vue'
import {ref,computed} from 'vue'
import {useI18n} from 'vue-i18n'
const {t}=useI18n()
type Target={execution_mode:string,route_hash:string}
type Change=Target & {id:string,base_revision:number,old_mode:string,old_hash:string,reference:string,state:string,proposer:string,reviewer:string,created_at:string}
const props=defineProps<{actor?:string,binding:{app_id:string,agent_id:string,routes:{scope:string,required:boolean}[]},api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
const base='applications/'+props.binding.app_id+'/coverage/releases'
const scope=ref(''),mode=ref(''),hash=ref(''),ticket=ref(''),busy=ref(false),error=ref(false)
const history=ref<{baseline:Target & {revision:number,managed:boolean,bypass_risk:boolean},items:Change[]}>()
const current=computed(()=>history.value?.baseline)
const pending=computed(()=>history.value?.items.some(r=>r.state==='PENDING'&&r.base_revision===current.value?.revision))
async function sync(action='',body?:unknown){
 if(busy.value)return
 busy.value=true;error.value=false
 try{
  if(action)await props.api(base+(action==='new'?'':action),'POST',body)
  history.value=undefined
  mode.value=hash.value=ticket.value=''
  if(scope.value)history.value=await props.api(base+'?agent='+props.binding.agent_id+'&scope='+encodeURIComponent(scope.value))
 }catch{error.value=true}
 finally{busy.value=false}
}
const ticketInput=ref<HTMLInputElement>()
function prepareRollback(r:Change){
 mode.value=r.old_mode
 hash.value=r.old_hash
 ticket.value=''
 ticketInput.value?.focus()
}
function propose(){
 sync('new',{scope:scope.value,agent_id:props.binding.agent_id,revision:current.value?.revision,execution_mode:mode.value,route_hash:hash.value,reference:ticket.value,bypass_risk:false})
}
function decide(r:Change,action:string){
 if(confirm(t('relConfirm')+' '+r.reference+' · '+t('rel'+action)))sync('/'+r.id+'/'+action)
}
</script>
<template>
<section class="releases">
 <h3>{{t('relTitle')}}</h3><p>{{t('relHelp')}}</p>
 <fieldset :disabled="busy">
 <select id="releaseScope" :aria-label="t('obRoute')" v-model="scope" @change="sync()"><option value="">{{t('relPick')}}</option><option v-for="r in binding.routes.filter(r=>r.required)" :key="r.scope">{{r.scope}}</option></select>
 <button @click="sync()">{{t('refresh')}}</button>
 <p v-if="error" role="alert">{{t('relError')}}</p>
 <template v-if="current && history">
 <Fleet :api="api" :revision="current.revision" :path="'applications/'+binding.app_id+'/coverage/fleet?agent='+binding.agent_id+'&scope='+encodeURIComponent(scope)"/>
 <article><b>v{{current.revision}} · {{t('ob_'+current.execution_mode)}} · {{t(current.managed?'relManaged':'relLegacy')}}</b>
 <strong v-if="current.bypass_risk"> BYPASS</strong><code>{{current.route_hash||'—'}}</code></article>
 <form v-if="!pending" @submit.prevent="propose">
 <select required :aria-label="t('mode')" v-model="mode"><option value="">{{t('mode')}}</option><option v-for="m in ['autonomous','on_behalf_of']" :key="m" :value="m">{{t('ob_'+m)}}</option></select>
 <input required v-model.trim="hash" placeholder="SHA-256" aria-label="SHA-256" pattern="[a-f0-9]{64}">
 <input ref="ticketInput" required v-model.trim="ticket" :placeholder="t('relTicket')" :aria-label="t('relTicket')" pattern="[a-zA-Z0-9_.:\-]{1,128}">
 <button>{{t('relSubmit')}}</button>
 </form>
 <article v-for="r in history.items" :key="r.id">
 <b>{{r.reference}} · {{t('rel'+r.state)}} · v{{r.base_revision}}</b>
 <small>{{new Date(r.created_at).toLocaleString()}} · {{r.proposer}} → {{r.reviewer||'—'}}</small>
 <code>− {{t('ob_'+r.old_mode)}} · {{r.old_hash||'—'}}</code>
 <code>+ {{t('ob_'+r.execution_mode)}} · {{r.route_hash}}</code>
 <template v-if="r.state==='PENDING'">
 <button v-if="actor===r.proposer" @click="decide(r,'withdraw')">{{t('relwithdraw')}}</button>
 <template v-else><button :disabled="r.base_revision!==current.revision" @click="decide(r,'approve')">{{t('relapprove')}}</button>
 <button @click="decide(r,'reject')">{{t('relreject')}}</button></template>
 </template>
 <button v-if="r.state==='APPROVED'&&r.old_hash&&!pending" @click="prepareRollback(r)">{{t('relUndo')}}</button>
 </article>
 </template>
 </fieldset>
</section>
</template>
<style scoped>
.releases{margin-top:20px;border-top:4px solid #138477;overflow-wrap:anywhere}
fieldset{padding:0;border:none;min-width:0}
article small{display:block;margin:8px 0;color:#536782}
article button,fieldset>button{margin:8px 8px 0 0}
article button:first-of-type{background:#006e63;color:white}
article{margin:16px 0;padding:16px;border-radius:12px;background:#f2f7fb}
article code{font-size:12px;margin:6px 0}
article code+code{color:#006955;background:#dff6ef!important}
form{display:flex;flex-wrap:wrap;gap:10px}
form>*{flex:1 1 150px;min-width:0}
form button{background:#087568;color:white}
strong{color:#a2461c}
</style>
