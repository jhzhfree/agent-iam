<script setup lang="ts">
import {onMounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
import type Keycloak from 'keycloak-js'
type Task={id:string;agent_name:string;agent_id:string;app_name:string;app_id:string;scope:string;execution_id:string;valid_until:string;consented_at:string|null;mandate:string}
const props=defineProps<{kc:Keycloak}>()
const {t,locale}=useI18n()
const profile=ref<{user_name:string;department:string}>()
const apps=ref<{name:string;client_id:string;login_url:string}[]>([])
const tasks=ref<Task[]>([]),busy=ref(false),error=ref('')
async function refresh(task?:Task,approve=false){
  if(busy.value)return
  if(task&&!confirm(t(approve?'allowTask':'withdrawTask')+' · '+task.agent_name+' → '+task.app_name+' / '+task.scope+' / '+task.execution_id))return
  busy.value=true
  error.value=''
  apps.value=[]
  tasks.value=[]
  profile.value=undefined
  try{
    await props.kc.updateToken(30)
    const headers={Authorization:'Bearer '+props.kc.token,'Content-Type':'application/json'}
    if(task){
      const res=await fetch('/api/v1/me/delegations/'+task.id,{method:'POST',headers,body:JSON.stringify({approve})})
      if(!res.ok)throw Error()
    }
    const res=await fetch('/api/v1/me',{headers})
    if(!res.ok)throw Error()
    const data=await res.json()
    profile.value=data.profile
    tasks.value=data.delegations
    apps.value=data.applications
  }catch{error.value=t('employeeError')}
  finally{busy.value=false}
}
onMounted(()=>refresh())
</script>
<template>
 <header>
  <div><strong>Agent IAM</strong><small>{{t('employeeHome')}}</small></div>
  <div class="header-actions">
   <select v-model="locale" aria-label="Language"><option value="zh-CN">中文</option><option value="en-US">English</option></select>
   <button @click="kc.accountManagement()">{{t('accountSecurity')}}</button>
   <button @click="kc.logout()">{{t('logout')}}</button>
  </div>
 </header>
 <main>
  <h1 v-if="profile">{{profile.user_name}} · {{profile.department||t('employeeHome')}}</h1>
  <section v-if="profile">
   <h2>{{t('staffApps')}}</h2>
   <p v-if="!apps.length">{{t('empty')}}</p>
   <a v-for="a in apps" :href="a.login_url" :key="a.client_id" rel="noopener noreferrer" target="_blank">{{a.name}} · {{a.client_id}} ↗</a>
  </section>
  <h2>{{t('myDelegations')}}</h2>
  <p>{{t('delegationHelp')}}</p>
  <button :disabled="busy" @click="refresh()">{{t('refresh')}}</button>
  <p v-if="error" role="alert">{{error}}</p>
  <p v-else-if="!busy&&!tasks.length">{{t('noTasks')}}</p>
  <section v-for="task in tasks" :key="task.id" class="task">
   <h3>{{task.agent_name}} → {{task.app_name}}</h3>
   <p>{{task.scope}} · {{task.execution_id}}</p>
   <p>{{t('mandate')}} {{task.mandate}} · {{t('scopeExpiry')}} {{new Date(task.valid_until).toLocaleString(locale)}}</p>
   <p>Agent ID {{task.agent_id}} · App ID {{task.app_id}}</p>
   <strong v-if="task.consented_at">{{t('allowedTask')}}</strong>
   <button v-else class="primary" @click="refresh(task,true)">{{t('allowTask')}}</button>
   <button @click="refresh(task,false)">{{t('withdrawTask')}}</button>
  </section>
 </main>
</template>
<style scoped>
a{display:inline-block;background:#15394c;color:white;padding:14px 22px;border-radius:10px;margin:0 10px 10px 0;text-decoration:none}
main{max-width:1000px;margin:auto;padding:24px}
.task{background:white;border:1px solid #dce4e8;border-radius:12px;margin:16px 0;padding:18px;overflow-wrap:anywhere}
.task h3{margin-top:0}
.task strong{color:#176b58;margin-right:12px}
</style>
