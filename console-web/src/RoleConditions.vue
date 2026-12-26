<script setup lang="ts">
import {computed,onMounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
type Role={id:string,name:string,revision:number,required_department?:string,position_group_id?:string}
type Position={id:string,display_name:string,external_id:string,revision:number}
const props=defineProps<{base:string,role:Role,api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
const emit=defineEmits<{saved:[],close:[]}>()
const {t,locale}=useI18n()
type Entry={id:string,revision:number,requester:string,completed_at:string,created_at:string,decided_by?:string,
 outcome:string,prior_department?:string,prior_position?:string,department?:string,position_id?:string,baseline_known:boolean}
const history=ref<Entry[]>([])
const showHistory=ref(false),historyError=ref(false),loadingHistory=ref(false)
const dateTime=(date:string)=>new Date(date).toLocaleString(locale.value)
const condition=(department?:string,position?:string)=>[department||t('rcAny'),position||t('rcAny')].join(' / ')
async function toggleHistory(){
 showHistory.value=!showHistory.value
 if(!showHistory.value)return
 loadingHistory.value=true
 historyError.value=false
 try{history.value=await props.api(path+'/conditions/history')}
 catch{historyError.value=true}
 finally{loadingHistory.value=false}
}
const dept=ref(props.role.required_department||''),job=ref(props.role.position_group_id||'')
const positions=ref<Position[]>([]),rows=ref<{agent_id:string,name:string,eligibility:string,review_id?:string,proposed?:string}[]>([])
const pending=ref<{id:string,expires_at:string,requester:string,mine:boolean,revision:number,department?:string,position_id?:string,position_revision?:number}>()
const stale=computed(()=>pending.value && (pending.value.revision!==props.role.revision ||
 (pending.value.position_id && !positions.value.some(p=>p.id===pending.value?.position_id && p.revision===pending.value.position_revision))))
const eligible=(value:string)=>value==='MATCH'||value==='UNRESTRICTED'
const stamp=ref('')
const impact=computed(()=>pending.value && stamp.value && !stale.value &&
 rows.value.every(r=>r.review_id===pending.value?.id && r.proposed) ?
 rows.value.map(r=>({...r,delta:Number(eligible(r.proposed!))-Number(eligible(r.eligibility))}))
 .sort((a,b)=>b.delta-a.delta) : null)
const busy=ref(true),error=ref(false)
const changed=computed(()=>dept.value!==(props.role.required_department||'')||job.value!==(props.role.position_group_id||''))
const path=props.base+'/'+props.role.id
onMounted(load)
async function load(){
 busy.value=true
 error.value=false
 stamp.value=''
 rows.value=[]
 try{
  const [options,requests]=await Promise.all([props.api(props.base+'/positions'),props.api(path+'/conditions')])
  positions.value=options
  pending.value=requests[0]
  if(pending.value){
   const preview=await props.api(path+'/conditions/'+pending.value.id+'/preview')
   rows.value=preview.rows
   stamp.value=preview.stamp
  }else rows.value=await props.api(path+'/eligibility')
 }catch{error.value=true}
 finally{busy.value=false}
}
async function decide(approve:boolean){
 if(!pending.value||busy.value||(approve&&!impact.value)||!confirm(t(approve?'rcApprove':pending.value.mine?'rcWithdraw':'rcReject')+'?'))return
 busy.value=true
 try{
  await props.api(path+'/conditions/'+pending.value.id,'POST',approve?{approve,stamp:stamp.value}:{approve})
  emit('saved')
 }catch{error.value=true}
 finally{busy.value=false}
}
async function save(){
 if(!changed.value||busy.value||!confirm(t('rcConfirm')))return
 busy.value=true
 try{
  await props.api(path+'/conditions','PUT',{revision:props.role.revision,department:dept.value,position:job.value||null,
    position_revision:positions.value.find(p=>p.id===job.value)?.revision,clear:!dept.value&&!job.value})
  emit('saved')
 }catch{error.value=true}
 finally{busy.value=false}
}
</script>
<template>
<div id="role-conditions">
 <div class="line"><b>{{t('rcTitle')}} · {{role.name}} · v{{role.revision}}</b><button @click="emit('close')">{{t('close')}}</button></div>
 <button class="history-toggle" :disabled="loadingHistory" :aria-expanded="showHistory" @click="toggleHistory">
  {{t(showHistory?'rcBack':'rcHistory')}}
 </button>
 <section v-if="showHistory" class="ledger">
  <h4>{{t('rcHistory')}} · {{t('rcLimit')}}</h4>
  <p v-if="historyError" role="alert">{{t('rcError')}}</p>
  <p v-else-if="!loadingHistory&&!history.length">{{t('rcNone')}}</p>
  <article v-for="item in history" :key="item.id">
   <div class="line"><b :class="item.outcome">{{t('rc'+item.outcome)}}</b><small>v{{item.revision}} · {{dateTime(item.completed_at)}}</small></div>
   <p>{{t('rcBefore')}} · {{item.baseline_known?condition(item.prior_department,item.prior_position):t('rcUnknown')}}</p>
   <p>{{t('rcAfter')}} · {{condition(item.department,item.position_id)}}</p>
   <small>{{t('rcBy')}} · {{item.requester}} · {{dateTime(item.created_at)}}</small>
   <small v-if="item.decided_by">{{t('rcActor')}} · {{item.decided_by}}</small>
   <small>ID · {{item.id}}</small>
  </article>
 </section>
 <template v-else>
 <p>{{t('rcHint')}}</p>
 <section v-if="pending" class="review">
  <b>{{t('rcPending')}} · v{{pending.revision}}</b>
  <small>{{pending.requester}}</small>
  <p class="deadline">{{t('rcUntil')}} · {{dateTime(pending.expires_at)}}</p>
  <p>{{t('rcDepartment')}} · {{pending.department||t('rcAny')}}</p>
  <p>{{t('rcPosition')}} · {{positions.find(p=>p.id===pending?.position_id)?.display_name||pending.position_id||t('rcAny')}} <span v-if="pending.position_id">· {{pending.position_id}} v{{pending.position_revision}}</span></p>
  <p v-if="stale">{{t('rcStale')}}</p>
  <template v-else-if="impact">
   <h4>{{t('rcImpact')}} · {{impact.length}}</h4>
   <p>{{t('rcForecast')}}</p>
   <div class="counts">
    <b v-for="d in [1,-1,0]" :key="d" :class="{gain:d===1,loss:d===-1}">{{t(d===1?'rcGain':d===-1?'rcLoss':'rcSame')}} · {{impact.filter(r=>r.delta===d).length}}</b>
   </div>
  </template>
  <p v-else-if="!busy && !error" role="alert">{{t('rcError')}}</p>
  <p>{{t('rcVerify')}}</p>
  <button :disabled="busy" @click="load">{{t('rcRefresh')}}</button>
  <button v-if="!pending.mine" class="apply" :disabled="busy||error||!impact" @click="decide(true)">{{t('rcApprove')}}</button>
  <button :disabled="busy||error" @click="decide(false)">{{t(pending.mine?'rcWithdraw':'rcReject')}}</button>
 </section>
 <div class="rules">
  <label>{{t('rcDepartment')}}<input v-model.trim="dept" :disabled="busy||!!pending" maxlength="128" :placeholder="t('rcAny')"></label>
  <label>{{t('rcPosition')}}<select v-model="job" :disabled="busy||!!pending"><option value="">{{t('rcAny')}}</option><option v-for="p in positions" :key="p.id" :value="p.id">{{p.display_name}} · {{p.external_id}}</option></select></label>
 </div>
 <button v-if="!pending" class="apply" :disabled="busy||error||!changed" @click="save">{{t('rcApply')}}</button>
 <p role="alert" v-if="error">{{t('rcError')}}</p>
 <h4>{{t(impact?'rcCompare':'rcCurrent')}} · {{rows.length}}</h4>
 <div v-for="r in impact??rows" :key="r.agent_id" class="line member">
  <span>{{r.name}}<small>{{r.agent_id}}</small></span>
  <strong v-if="impact && r.proposed" :class="{gain:!eligible(r.eligibility)&&eligible(r.proposed),loss:eligible(r.eligibility)&&!eligible(r.proposed)}">
   {{t('rc'+r.eligibility)}} → {{t('rc'+r.proposed)}}
  </strong>
  <strong v-else :class="{pass:r.eligibility==='MATCH'||r.eligibility==='UNRESTRICTED'}">{{t('rc'+r.eligibility)}}</strong>
 </div>
 </template>
</div>
</template>
<style scoped>
.history-toggle{margin:12px 0;background:#173b58;color:white}
.ledger article{padding:16px;background:white;border:1px solid #d4e5ea;border-radius:12px;margin:10px 0}
.ledger b,.deadline{display:inline-block;border-radius:8px;padding:6px 10px;background:#eef2f7}
.ledger .APPROVED{background:#dcfce7;color:#146045}
.ledger .REJECTED{background:#ffe4e6;color:#9f1239}
.ledger .EXPIRED,.deadline{background:#fff1d7;color:#874608}
.ledger p{margin:7px 0}
.counts{display:flex;gap:8px;flex-wrap:wrap}
.counts b,.member strong{padding:6px 10px;border-radius:8px;font-size:13px}
.counts b,.member strong:not(.pass){background:#eef2f7;color:#445872}
.counts .gain,.member strong.gain:not(.pass){background:#ffedd5;color:#903409}
.counts .loss,.member strong.loss:not(.pass){background:#dbeafe;color:#164994}
.review{padding:16px;background:#eff6ff;border-left:4px solid #2563eb;border-radius:10px;overflow-wrap:anywhere;color:#19385e}.review small{display:block;margin-top:6px}.review button{margin-right:8px}
#role-conditions{background:linear-gradient(125deg,#eefaf6,#eef4fc);border:1px solid #b7ded7;border-radius:15px;padding:20px;margin:15px 0;overflow-wrap:anywhere;color:#153752}
.line{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;gap:10px}
.rules{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:16px}
.rules label,.rules select,.rules input{width:100%;min-width:0;display:block}
p,small{font-size:13px;color:#466079;line-height:1.65}
small{display:block}
.member{border-radius:10px;background:white;margin-top:8px;padding:12px}
strong,[role=alert]{color:#a04709}
.pass{color:#087469}
.apply{background:#08695f;color:white;margin-top:14px}
@media(max-width:680px){.rules{grid-template-columns:1fr}}
</style>
