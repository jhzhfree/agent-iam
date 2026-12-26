<script setup lang="ts">
import {computed,onMounted,ref} from 'vue'
import {useI18n} from 'vue-i18n'
const {t}=useI18n()
type Profile={endpoint:string,target:string,resource:string,auth:string,revision:number,archived?:boolean}
const props=defineProps<{api:(path:string,method?:string,body?:unknown)=>Promise<any>,path:string,alias:string,endpoint:string,target:string,resource:string}>()
const auth=defineModel<string>({required:true})
defineEmits<{restore:[profile:Profile]}>()
const saved=ref<Profile>(),busy=ref(false),error=ref(false)
const variable=computed(()=>'SEC_UPSTREAM_'+props.alias)
const available=computed(()=>saved.value?.revision&&!saved.value.archived)
async function update(method='GET'){
 if(busy.value)return
 if(method==='DELETE'&&!confirm(t('cpConfirm')))return
 busy.value=true;error.value=false
 try{
  const revision=saved.value?.revision
  if(method==='PUT')await props.api(props.path,method,{revision,endpoint:props.endpoint,target:props.target,resource:props.resource,auth:auth.value})
  if(method==='DELETE')await props.api(props.path+'?revision='+revision,method)
  saved.value=await props.api(props.path)
 }catch{error.value=true}
 finally{busy.value=false}
}
onMounted(()=>update())
</script>
<template>
<div id="connector-profile">
 <header><b>{{t('cpTitle')}}</b><span v-if="saved">{{available?'v'+saved.revision:t('cpNew')}}</span></header>
 <label>{{t('cpAuth')}}<select id="cpAuth" v-model="auth"><option value="bearer">Bearer</option><option value="api_key">API Key · X-API-Key</option><option value="oauth2">OAuth 2.0 · Client Credentials</option></select></label>
 <code>{{variable}} · {{variable}}_FILE<template v-if="auth==='oauth2'"><br>{{variable}}_CLIENT_ID · {{variable}}_TOKEN_URL</template></code>
 <p>{{t('cpHint')}}</p>
 <p v-if="available&&saved">{{saved.auth}} · {{saved.target}} → {{saved.endpoint}} · {{saved.resource}}</p>
 <div class="actions">
  <button id="cpSave" :disabled="busy||!saved||!endpoint||!target||!resource" @click="update('PUT')">{{t('cpSave')}}</button>
  <button v-if="available&&saved" id="cpRestore" :disabled="busy" @click="$emit('restore',saved)">{{t('cpLoad')}}</button>
  <button v-if="available" :disabled="busy" @click="update('DELETE')">{{t('cpArchive')}}</button>
  <button :disabled="busy" @click="update()">{{t('refresh')}}</button>
 </div>
 <p role="alert" v-if="error">{{t('cpError')}}</p>
</div>
</template>
<style scoped>
#connector-profile{margin:20px 0;padding:18px;background:#eef8f7;border:1px solid #b1dbd6;border-radius:14px;overflow-wrap:anywhere}
#connector-profile header{display:flex;align-items:center;justify-content:space-between;background:none;padding:0;border:0;position:static;height:auto}
header span{color:#067261;font-size:13px}
label{display:block;margin:14px 0}
#connector-profile code{display:block;padding:12px;border-radius:9px;white-space:normal;background:#12344a;color:#b3ffec;line-height:1.8}
p{font-size:13px;color:#355568;line-height:1.6}
.actions{display:flex;gap:8px;flex-wrap:wrap}
#cpSave{background:#056b61;color:white}
p[role=alert]{color:#a13a11}
@media(max-width:520px){.actions{display:grid;grid-template-columns:1fr 1fr}.actions button{white-space:normal}}
</style>
