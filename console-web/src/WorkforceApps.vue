<script setup lang="ts">
import {ref} from 'vue'
import {useI18n} from 'vue-i18n'
const {t}=useI18n()
const props=defineProps<{api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
type Entry={client_id:string;name:string;login_url:string;directory_group_id:string;enabled:boolean;revision:number}
const blank=():Entry=>({client_id:'',name:'',login_url:'',directory_group_id:'',enabled:true,revision:0})
const rows=ref<Entry[]>([]),groups=ref<{id:string;display_name:string;external_id:string}[]>([])
const form=ref(blank()),busy=ref(false),error=ref(''),ready=ref(false)
async function load(){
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
   </p>
  </template>
 </section>
</template>
