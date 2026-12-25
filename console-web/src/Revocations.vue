<script setup lang="ts">
import {computed,ref,onMounted} from 'vue'
import {useI18n} from 'vue-i18n'
const props=defineProps<{api:(path:string,method?:string)=>Promise<any>}>()
const {t,locale}=useI18n()
type Review={id:string,name:string,agent_id:string,reference:string|null,status:string,mine:boolean,requested_by:string,reviewed_by:string|null,created_at:string,expires_at:string,reviewed_at:string|null,keycloak_sync:string|null,gateway_receipt:string|null}
const rows=ref<Review[]>([]),busy=ref(false),filter=ref('all'),search=ref(''),message=ref(''),error=ref('')
const filters=['all','mine','waiting','issues']
const matches=(r:Review,key:string)=>key==='all'||(key==='issues'
 ?r.status==='REVOKED'&&(!r.keycloak_sync||r.keycloak_sync==='FAILED'||r.gateway_receipt==='PENDING')
 :r.status==='PENDING'&&r.mine===(key==='mine'))
const visible=computed(()=>rows.value.filter(r=>matches(r,filter.value)&&[r.name,r.agent_id,r.id,r.reference,r.requested_by,r.reviewed_by].join(' ').toLowerCase().includes(search.value.trim().toLowerCase())))
async function load(){
 if(busy.value)return
 busy.value=true;error.value=''
 try{rows.value=await props.api('revocations')}
 catch{rows.value=[];error.value=t('error')}
 finally{busy.value=false}
}
onMounted(load)
defineExpose({load})
async function decide(row:Review,action:string){
 if(busy.value||!confirm(t('rv_'+action)+' · '+row.name+'\n'+row.agent_id+'\n'+(row.reference||t('rv_direct'))+'\n'+t('rv_scope')))return
 busy.value=true;message.value='';error.value=''
 let failed=false
 try{
  const r=await props.api('revocations/'+row.id+'/'+action,'POST')
  message.value=t('rv_'+r.state)+(r.keycloak_sync==='FAILED'?' · '+t('syncFailed'):'')+(r.gateway_receipt==='PENDING'?' · '+t('receiptPending'):'')
 }catch{failed=true}
 finally{busy.value=false;await load();if(failed)error.value=t('rv_failed')}
}
const when=(date:string)=>new Date(date).toLocaleString(locale.value)
</script>
<template>
<div class="rv" :aria-busy="busy">
 <div class="rv-top"><strong>{{t('rv_policy')}}</strong><p>{{t('rv_scope')}}</p></div>
 <div class="rv-cards">
  <button v-for="k in filters" :key="k" :aria-pressed="filter===k" @click="filter=k">{{t('rv_'+k)}}<b>{{rows.filter(r=>matches(r,k)).length}}</b></button>
 </div>
 <div class="rv-search"><input type="search" v-model="search" :aria-label="t('rv_search')" :placeholder="t('rv_search')"><small>{{t('rv_limit')}}</small></div>
 <p role="alert" v-if="error">{{error}}</p><p role="status" v-if="message">{{message}}</p>
 <p v-if="!visible.length&&!busy&&!error">{{t('rv_empty')}}</p>
 <article v-for="r in visible" :key="r.id" :data-review="r.id">
  <div><span :class="r.status">{{t('rv_'+r.status)}}</span> <strong>{{r.name}}</strong><small>{{r.agent_id}}</small><small>{{r.reference?.split("/").slice(1).join(" · ")||t('rv_direct')}}</small></div>
  <div>{{t('rv_requester')}} · {{r.requested_by}}<small>{{when(r.created_at)}}</small>
   <small v-if="r.reviewed_by">{{t('rv_reviewer')}} · {{r.reviewed_by}} · {{when(r.reviewed_at!)}}</small>
   <small v-else>{{t('rv_expiry')}} · {{when(r.expires_at)}}</small>
   <small>{{t('rv_id')}} · {{r.id}}</small>
  </div>
  <div v-if="r.status==='PENDING'" class="rv-actions">
   <button v-if="r.mine" :disabled="busy" @click="decide(r,'cancel')">{{t('rv_cancel')}}</button>
   <template v-else><button :disabled="busy" @click="decide(r,'reject')">{{t('rv_reject')}}</button>
   <button class="rv-approve" :disabled="busy" @click="decide(r,'approve')">{{t('rv_approve')}}</button></template>
  </div>
  <div v-if="r.status==='REVOKED'">Keycloak · {{r.keycloak_sync||t('rv_unknown')}}<small>{{t('rv_receipt')}} · {{r.gateway_receipt||t('rv_unknown')}}</small></div>
 </article>
</div>
</template>
<style scoped>
.rv{display:grid;gap:14px;min-width:0;overflow-wrap:anywhere;grid-template-columns:minmax(0,1fr)}
.rv-top{background:linear-gradient(105deg,#132d4b,#10635f);color:white;padding:20px 22px;border-radius:14px}
.rv-top strong{font-size:17px}.rv-top p{color:#d8edee;margin:7px 0 0;line-height:1.6}
.rv-cards{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px}
.rv button,.rv article,.rv input{border:1px solid #dce5ee;background:white;color:#264361;border-radius:10px;padding:10px 14px}
.rv-cards button{text-align:left;font-weight:500;padding:16px}.rv-cards b{display:block;font-size:26px;margin-top:6px}
.rv-cards button[aria-pressed=true]{border-color:#08796d;box-shadow:0 0 0 1px #08796d;color:#08796d}
.rv-search,.rv-actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap}.rv input{width:min(100%,420px);min-width:0}
.rv article{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr) minmax(160px,auto);align-items:center;padding:20px;gap:16px;line-height:1.65}
.rv small{display:block;color:#526781;margin-top:5px}.rv article span{display:inline-block;background:#edf2fa;border-radius:6px;padding:2px 8px;font-size:12px}
.rv article .PENDING{background:#fff1d4;color:#854900}.rv article .REVOKED{background:#e4f5ef;color:#006c57}
.rv .rv-approve{color:white;background:#a23339;border-color:#a23339}.rv [role=alert]{color:#aa2631}
@media(max-width:1050px){.rv article{grid-template-columns:minmax(0,1fr)}.rv-cards{grid-template-columns:repeat(2,minmax(0,1fr))}}
</style>
