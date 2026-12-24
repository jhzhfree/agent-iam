<script setup lang="ts">
import {onMounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const {t}=useI18n()
const workforce=ref('')
type Scope={workforce_client_id:string|null;id:string;agent_id:string;scope:string;execution_mode:string;route_hash:string;status:string;registered_by:string;verified_by:string|null;evidence:string|null;valid_until:string|null}
const props=defineProps<{app:string;api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
const rows=ref<Scope[]>([]),agent=ref(''),scope=ref(''),mode=ref(''),hash=ref(''),busy=ref(false),error=ref('')
const selected=ref<Scope>(),evidence=ref(''),hours=ref(24),allowed=ref(false),blocked=ref(false),denied=ref(false)
const base='execution/scopes'
function select(row?:Scope){
  selected.value=row
  evidence.value=''
  allowed.value=blocked.value=denied.value=false
}
async function load(){
  busy.value=true
  error.value=''
  select()
  rows.value=[]
  try{rows.value=await props.api(base+'?app_id='+props.app)}
  catch{error.value=t('error')}
  finally{busy.value=false}
}
async function save(attest:boolean){
  if(busy.value)return
  const row=selected.value
  if(attest&&(!row||!allowed.value||!blocked.value||!denied.value))return
  const message=attest?t('attestScope')+' '+row!.scope+' / '+row!.agent_id:t('replaceScope')+' '+scope.value+' / '+agent.value
  if(!confirm(message))return
  busy.value=true
  try{
    if(attest)await props.api(base+'/'+row!.id+'/attest','POST',{evidence:evidence.value,hours:hours.value,
      proxy_allowed:allowed.value,direct_denied:denied.value,policy_blocked:blocked.value})
    else await props.api(base,'POST',{agent_id:agent.value,app_id:props.app,scope:scope.value,execution_mode:mode.value,route_hash:hash.value,workforce_client_id:mode.value==='on_behalf_of'?workforce.value||null:null})
    await load()
  }catch{error.value=t('scopeError')}
  finally{busy.value=false}
}
onMounted(load)
</script>
<template>
 <section>
  <h2>{{t('scopeLedger')}}</h2>
  <p>{{t('scopeHint')}}</p>
  <button :disabled="busy" @click="load">{{t('refresh')}}</button>
  <p role="alert">{{error}}</p>
  <form @submit.prevent="save(false)">
   <div class="fields">
    <label>{{t('agent_id')}}<input v-model.trim="agent" required></label>
    <label>{{t('routeScope')}}<input v-model.trim="scope" placeholder="proxy:api:orders" required></label>
    <label>{{t('execMode')}}<select v-model="mode" required><option disabled value="">—</option>
     <option v-for="item in ['autonomous','on_behalf_of']" :key="item" :value="item">{{t(item)}}</option>
    </select></label>
    <label v-if="mode==='on_behalf_of'">{{t('staffApps')}} · OIDC Client ID<input v-model.trim="workforce" maxlength="100" pattern="[a-zA-Z0-9_\-]+"></label>
    <label>{{t('routeHash')}}<input v-model.trim="hash" required pattern="[a-f0-9]{64}"></label>
   </div>
   <button :disabled="busy">{{t('registerScope')}}</button>
  </form>
  <div class="table"><table>
   <thead><tr><th v-for="key in ['routeScope','agent_id','execMode','scopeProof','scopeExpiry']" :key="key">{{t(key)}}</th></tr></thead>
   <tbody><tr v-for="r in rows" :key="r.id">
    <td>{{r.scope}} · {{r.workforce_client_id || '—'}}<details><summary>{{t('routeHash')}}</summary>{{r.route_hash}}<br>{{r.id}}</details></td>
    <td>{{r.agent_id}}</td><td>{{t(r.execution_mode)}}</td>
    <td>{{t('proof_'+r.status)}} · {{r.evidence||'—'}}<br>{{r.registered_by}} → {{r.verified_by||'—'}}</td>
    <td>{{r.valid_until||'—'}}<button v-if="r.status==='PENDING'" :disabled="busy" @click="select(r)">{{t('attestScope')}}</button></td>
   </tr></tbody>
  </table></div>
  <form v-if="selected" @submit.prevent="save(true)">
   <p>{{selected.agent_id}} · {{selected.scope}} · {{selected.route_hash}} · OIDC {{selected.workforce_client_id || '—'}}</p>
   <label><input type="checkbox" v-model="allowed" required>{{t('proxyAllowed')}}</label>
   <label><input type="checkbox" v-model="denied" required>{{t('directDenied')}}</label>
   <label><input type="checkbox" v-model="blocked" required>{{t('policyBlocked')}}</label>
   <label>{{t('scopeProof')}}<input v-model.trim="evidence" pattern="[a-zA-Z0-9_.:\-]{1,128}" required></label>
   <label>{{t('scopeHours')}}<input type="number" v-model.number="hours" min="1" max="720" required></label>
   <button :disabled="busy">{{t('attestScope')}}</button>
  </form>
 </section>
</template>
