<script setup lang="ts">
import {ref} from 'vue'
import {useI18n} from 'vue-i18n'
const {t}=useI18n()
const props=defineProps<{api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
type Entry={client_id:string;name:string;login_url:string;directory_group_id:string;enabled:boolean;revision:number;required_acr?:string;max_age_seconds?:number;review_days?:number}
const blank=():Entry=>({client_id:'',name:'',login_url:'',directory_group_id:'',enabled:true,revision:0})
const rows=ref<Entry[]>([]),groups=ref<{id:string;display_name:string;external_id:string}[]>([])
const form=ref(blank()),busy=ref(false),error=ref(''),ready=ref(false)
async function load(){
  selected.value=undefined
  ready.value=false
  busy.value=true
  error.value=''
  try{
    const [apps,org]=await Promise.all([props.api('workforce/apps'),props.api('directory/organization')])
    groups.value=org.nodes
    rows.value=apps
    form.value=blank()
    ready.value=true
  }catch{error.value=t('error')}
  finally{busy.value=false}
}
async function save(){
  const {client_id,...data}=form.value
  if(busy.value||!confirm(t('saveApp')+' '+client_id+' → '+data.login_url))return
  busy.value=true
  try{
    await props.api('workforce/apps/'+encodeURIComponent(client_id),'PUT',data)
    await load()
  }catch{error.value=t('error')}
  finally{busy.value=false}
}
const selected=ref<Entry>(),reviews=ref<any[]>([])
async function selectPolicy(row:Entry){
  busy.value=true
  error.value=''
  selected.value={...row}
  reviews.value=[]
  try{reviews.value=await props.api('workforce/apps/'+row.client_id+'/reviews')}
  catch{error.value=t('error')}
  finally{busy.value=false}
}
async function updatePolicy(person?:any,approve=false){
  const row=selected.value
  if(!row||busy.value)return
  const {client_id,revision,required_acr,max_age_seconds,review_days}=row
  const msg=person?t(approve?'retainUser':'denyUser')+' '+person.user_name:t('policyWarning')
  if(!confirm(client_id+' · '+msg))return
  busy.value=true
  try{
    const path='workforce/apps/'+client_id
    if(person){
      const {binding_id,user_revision,review_revision}=person
      await props.api(path+'/reviews/'+person.owner_id,'PUT',{revision,binding_id,user_revision,review_revision,approve})
    }else await props.api(path+'/policy','PUT',{revision,required_acr,max_age_seconds,review_days})
    await load()
    const current=rows.value.find(a=>a.client_id===client_id)
    if(current&&ready.value)await selectPolicy(current)
  }catch{await load();error.value=t('error')}
  finally{busy.value=false}
}
</script>
<template>
 <section>
  <h2>{{t('staffApps')}}</h2>
  <p>{{t('staffHelp')}}</p>
  <button @click="load" :disabled="busy">{{t('refresh')}}</button>
  <p role="alert">{{error}}</p>
  <template v-if="ready">
   <form @submit.prevent="save">
    <div class="fields">
     <label>OIDC Client ID<input required pattern="[a-zA-Z0-9_\-]{1,100}" v-model.trim="form.client_id" :disabled="form.revision>0"></label>
     <label>{{t('name')}}<input v-model.trim="form.name" maxlength="128" required></label>
     <label>{{t('loginUrl')}}<input type="url" placeholder="https://app.example.org/login" v-model.trim="form.login_url" required></label>
     <label>{{t('orgTitle')}}<select v-model="form.directory_group_id" required>
      <option disabled value="">—</option>
      <option v-for="g in groups" :key="g.id" :value="g.id">{{g.display_name}} · {{g.external_id}}</option>
     </select></label>
     <label>{{t('enabled')}}<select v-model="form.enabled"><option :value="true">{{t('true')}}</option><option :value="false">{{t('false')}}</option></select></label>
    </div>
    <button :disabled="busy">{{t('saveApp')}}</button>
    <button type="button" @click="form=blank()">{{t('cancelGroup')}}</button>
   </form>
   <p v-for="r in rows" :key="r.client_id">
    {{r.name}} · {{r.client_id}} · {{r.login_url}} · {{t(String(r.enabled))}}
    <button @click="form={...r}" :disabled="busy">{{t('editRoute')}}</button>
    <button @click="selectPolicy(r)" :disabled="busy">{{t('appPolicy')}}</button>
   </p>
   <section v-if="selected">
    <h3>{{selected.client_id}} · {{t('appPolicy')}}</h3>
    <p>{{t('policyHelp')}}</p>
    <form @submit.prevent="updatePolicy()">
     <div class="fields">
      <label>ACR<input v-model.trim="selected.required_acr" maxlength="255"></label>
      <label>{{t('ageSeconds')}}<input type="number" required min="0" max="86400" v-model.number="selected.max_age_seconds"></label>
      <label>{{t('reviewDays')}}<input type="number" required min="0" max="90" v-model.number="selected.review_days"></label>
     </div>
     <button :disabled="busy">{{t('saveApp')}}</button>
    </form>
    <p v-for="r in reviews" :key="r.owner_id">
     {{r.user_name}} · {{t('review'+r.status)}}
     <time v-if="r.status==='APPROVED'">{{new Date(r.valid_until).toLocaleString()}}</time>
     <button :disabled="busy" @click="updatePolicy(r,true)">{{t('retainUser')}} ({{r.review_days}})</button>
     <button :disabled="busy" @click="updatePolicy(r,false)">{{t('denyUser')}}</button>
    </p>
   </section>
  </template>
 </section>
</template>
