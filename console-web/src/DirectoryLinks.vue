<script setup lang="ts">
import {ref} from 'vue'
import {useI18n} from 'vue-i18n'
type Person={id:string;externalId:string;userName:string;active:boolean;meta:{version:string}}
type Binding={agent_id:string;app_id:string;local_subject:string;enabled:boolean;assignment_revision:number;owner_id:string|null;scopes:string}
const props=defineProps<{app:string;api:(path:string,method?:string,body?:unknown)=>Promise<any>}>()
const {t}=useI18n()
const key=ref(''),person=ref<Person>(),rows=ref<Binding[]>([]),busy=ref(false),notice=ref('')
const login=ref(''),subject=ref('')
async function bindLogin(){
  const u=person.value
  if(!u||busy.value||!confirm(t(login.value?'unlinkIdentity':'confirmIdentity')+' '+u.externalId+' · '+(login.value||subject.value)))return
  busy.value=true
  const path='directory/'+u.id+'/identity'
  try{
    if(login.value)await props.api(path+'?subject='+encodeURIComponent(login.value),'DELETE')
    else await props.api(path,'POST',{subject:subject.value,revision:Number(u.meta.version.match(/[0-9]+/)?.[0])})
    busy.value=false
    await search()
  }catch{notice.value=t('linkError')}
  finally{busy.value=false}
}
async function search(){
  if(busy.value)return
  busy.value=true
  person.value=undefined
  notice.value=''
  try{
    const filter=encodeURIComponent('externalId eq "'+key.value+'"')
    const [data,bindings]=await Promise.all([props.api('scim/v2/Users?filter='+filter),props.api('bindings')])
    const found:Person=data.Resources[0]
    if(!found||found.externalId!==key.value){notice.value=t('empty');return}
    rows.value=bindings.filter((b:Binding)=>b.app_id===props.app&&(b.owner_id===found.id||(!b.owner_id&&b.enabled)))
    login.value=(await props.api('directory/'+found.id+'/identity'))[0]?.subject||''
    subject.value=''
    person.value=found
  }catch{notice.value=t('error')}
  finally{busy.value=false}
}
async function link(b:Binding){
  const u=person.value
  if(busy.value||!u?.active||!confirm(t('linkConfirm')+' '+u.externalId+' / '+u.userName+' → '+b.agent_id+' / '+b.local_subject+' · '+b.scopes))return
  busy.value=true
  try{
    await props.api('directory/'+u.id+'/bindings/'+b.agent_id+'/'+props.app,'PUT',{
      local_subject:b.local_subject,assignment_revision:b.assignment_revision,user_revision:Number(u.meta.version.match(/[0-9]+/)?.[0])
    })
    busy.value=false
    await search()
  }catch{notice.value=t('linkError');person.value=undefined}
  finally{busy.value=false}
}
</script>
<template>
 <section id="directory-links">
  <h2>{{t('directoryLinks')}}</h2>
  <p class="hint">{{t('directoryHint')}}</p>
  <form @submit.prevent="search">
   <label>{{t('externalId')}} <input v-model.trim="key" @input="person=undefined" maxlength="128" required :disabled="busy"></label>
   <button :disabled="busy">{{t('lookupUser')}}</button>
  </form>
  <p role="status">{{notice}}</p>
  <template v-if="person">
   <p>{{person.userName}} · {{person.externalId}} · {{t('enabled')}} {{t(String(person.active))}}</p>
   <form @submit.prevent="bindLogin">
    <label>{{t('employeeSubject')}}<input v-if="!login" v-model.trim="subject" required maxlength="255"><span v-else>{{login}}</span></label>
    <button :disabled="busy||(!login&&!person.active)">{{t(login?'unlinkIdentity':'bindIdentity')}}</button>
   </form>
   <div class="table"><table><thead><tr><th>{{t('agent_id')}}</th><th>{{t('local_subject')}}</th><th>{{t('scopes')}}</th><th>{{t('owner_id')}}</th></tr></thead>
   <tbody><tr v-for="b in rows" :key="b.agent_id">
    <td>{{b.agent_id}}</td><td>{{b.local_subject}}</td><td>{{b.scopes}}</td>
    <td v-if="b.owner_id&&b.enabled">{{t('linked')}}</td>
    <td v-else><button :disabled="busy||!person.active" @click="link(b)">{{t(b.owner_id?'reauthorize':'linkOwner')}}</button></td>
   </tr></tbody></table></div>
  </template>
 </section>
</template>
