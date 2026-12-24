<script setup lang="ts">
import {ref,onMounted,computed} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{app:string;api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
const {t}=useI18n()
const base='applications/'+props.app+'/coverage'
type Row={agent_id:string;agent_name:string;scope:string;revision:number|null;expected_mode:string|null;expected_hash:string|null;execution_mode:string|null;route_hash:string|null;bypass_risk:boolean|null;reference:string|null;finding:string;evidence:string|null;valid_until:string|null}
const empty=()=>({agent_id:'',scope:'',execution_mode:'',route_hash:'',reference:'',bypass_risk:false,revision:0})
const form=ref(empty()),busy=ref(false),error=ref(''),gaps=ref(false)
const report=ref<{items:Row[];required:number;verified:number;extra:number}>()
const rate=computed(()=>{
 const r=report.value
 return r?.required?Math.floor(r.verified*1000/r.required)/10+'%':'—'
})
function edit(row:Row){
 form.value={agent_id:row.agent_id,scope:row.scope,revision:row.revision||0,reference:row.reference||'',
   execution_mode:row.expected_mode||row.execution_mode||'',route_hash:row.expected_hash??(row.revision?'':row.route_hash||''),bypass_risk:!!row.bypass_risk}
}
async function load(){
 busy.value=true
 error.value=''
 report.value=undefined
 try{report.value=await props.api(base)}
 catch{error.value=t('error')}
 finally{busy.value=false}
}
async function save(){
 const data={...form.value,route_hash:form.value.route_hash||null}
 if(busy.value||!confirm(t('covConfirm')+' '+data.scope+' · '+data.agent_id))return
 busy.value=true
 try{
   await props.api(base,'PUT',data)
   form.value=empty()
   await load()
 }catch{await load();error.value=t('covError')}
 finally{busy.value=false}
}
onMounted(load)
</script>
<template>
 <section id="coverage">
  <h2>{{t('covTitle')}} · {{rate}}</h2>
  <p>{{t('covHint')}}</p>
  <p v-if="report" id="cov-summary">{{t('covCounts',{required:report.required,verified:report.verified,extra:report.extra})}}</p>
  <button :disabled="busy" @click="load">{{t('refresh')}}</button>
  <label><input type="checkbox" v-model="gaps">{{t('covGaps')}}</label>
  <p role="alert" v-if="error" class="error">{{error}}</p>
  <section v-if="report" class="table">
   <table><thead><tr><th v-for="key in ['agent_id','routeScope','covExpected','covActual','covEvidence','linkFinding','syncControl']" :key="key">{{t(key)}}</th></tr></thead>
    <tbody><tr v-for="r in report.items.filter(x=>!gaps||x.finding!=='VERIFIED')" :key="r.agent_id+r.scope">
     <td>{{r.agent_name}}<br>{{r.agent_id}}</td><td>{{r.scope}}<br>{{r.reference}}</td>
     <td>{{r.expected_mode?t(r.expected_mode):'—'}}<br>{{r.expected_hash||'—'}}</td>
     <td>{{r.execution_mode?t(r.execution_mode):'—'}}<br>{{r.route_hash||'—'}}</td>
     <td>{{r.evidence||'—'}}<br>{{r.valid_until?new Date(r.valid_until).toLocaleString():'—'}}</td>
     <td :class="{error:r.finding!=='VERIFIED'}">{{t('cov'+r.finding)}}</td>
     <td><button :disabled="busy" @click="edit(r)">{{t('editRoute')}}</button></td>
    </tr></tbody>
   </table>
  </section>
  <form @submit.prevent="save">
   <div class="fields">
    <label>{{t('agent_id')}}<input v-model.trim="form.agent_id" required :disabled="!!form.revision"></label>
    <label>{{t('routeScope')}}<input v-model.trim="form.scope" required :disabled="!!form.revision" placeholder="proxy:api:orders"></label>
    <label>{{t('execMode')}}<select v-model="form.execution_mode" required><option disabled value="">—</option><option v-for="m in ['autonomous','on_behalf_of']" :key="m" :value="m">{{t(m)}}</option></select></label>
    <label>{{t('routeHash')}}<input v-model.trim="form.route_hash" pattern="[0-9a-f]{64}"></label>
    <label>{{t('covRef')}}<input required v-model.trim="form.reference" maxlength="128"></label>
    <label><input v-model="form.bypass_risk" type="checkbox">{{t('covBYPASS')}}</label>
   </div>
   <button :disabled="busy">{{t('covSave')}}</button>
   <button type="button" @click="form=empty()">{{t('cancelGroup')}}</button>
  </form>
 </section>
</template>
