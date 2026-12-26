<script setup lang="ts">
import RoleConditions from './RoleConditions.vue'
import {computed, onMounted, ref} from 'vue'
import {useI18n} from 'vue-i18n'
type Group = {pending_review?:boolean;id:string;name:string;revision:number;enabled:boolean;scopes:string;members:number;directory_group_id:string|null}
type Binding = {agent_id:string;app_id:string;local_subject:string;group_id:string|null;assignment_revision:number;enabled:boolean;scopes:string}
const props=defineProps<{app:string;api:(path:string,method?:string,body?:unknown)=>Promise<any>}>()
const {t}=useI18n()
const base='applications/'+props.app+'/groups'
const role=ref<Group>()
const groups=ref<Group[]>([]),bindings=ref<Binding[]>([])
const name=ref(''),scopes=ref(''),enabled=ref(true),editing=ref<Group>()
const selected=ref(''),agent=ref(''),busy=ref(false),error=ref('')
const binding=computed(()=>bindings.value.find(b=>b.agent_id===agent.value))
const target=computed(()=>groups.value.find(g=>g.id===selected.value))
const overlap=computed(()=>binding.value?.scopes.split(' ').filter(s=>target.value?.scopes.split(' ').includes(s))||[])
function reset(g?:Group){
  editing.value=g
  name.value=g?.name||''
  scopes.value=g?.scopes||''
  enabled.value=g?.enabled??true
}
type Check={app_id:string;group_id:string;agent_id:string;owner_id:string|null;membership:string}
const report=ref<{group:Group;rows:Check[]}>()
async function reconcile(group:Group){
  busy.value=true
  report.value=undefined
  error.value=''
  try{
    const rows:Check[]=await props.api('directory/groups/'+group.directory_group_id+'/reconciliation')
    report.value={group,rows:rows.filter(r=>r.app_id===props.app&&r.group_id===group.id)}
  }catch{error.value=t('error')}
  finally{busy.value=false}
}
async function load(){
  role.value=undefined
  report.value=undefined
  busy.value=true
  error.value=''
  try{
    const [rows,all]=await Promise.all([props.api(base),props.api('bindings')])
    groups.value=rows
    bindings.value=all.filter((b:Binding)=>b.app_id===props.app&&b.enabled)
    selected.value=agent.value=''
    reset()
  }catch{error.value=t('error')}
  finally{busy.value=false}
}
onMounted(load)
async function submit(assign:boolean){
  if(busy.value)return
  const g=assign?target.value:editing.value,b=binding.value
  if(assign&&(!g||!b||!overlap.value.length))return
  const path=assign?base+'/'+g!.id+'/members/'+b!.agent_id:g?base+'/'+g.id:base
  const body=assign?{group_revision:g!.revision,assignment_revision:b!.assignment_revision}:
    g?{revision:g.revision,scopes:scopes.value,enabled:enabled.value}:{name:name.value,scopes:scopes.value}
  const description=assign?b!.agent_id+' → '+g!.name:name.value+' · '+scopes.value+' · '+t(String(enabled.value))
  if(!confirm(t('groupConfirm')+' '+description))return
  busy.value=true
  try{await props.api(path,assign||g?'PUT':'POST',body);await load()}
  catch{error.value=t('groupError')}
  finally{busy.value=false}
}
</script>
<template>
 <section id="app-groups">
  <h2>{{t('accessGroups')}}</h2>
  <p class="hint">{{t('groupHelp')}}</p>
  <button :disabled="busy" @click="load">{{t('refresh')}}</button>
  <p role="alert" v-if="error">{{error}}</p>
  <form @submit.prevent="submit(false)">
   <div class="fields">
    <label>{{t('name')}}<input v-model.trim="name" maxlength="128" required :disabled="!!editing"></label>
    <label>{{t('scopes')}}<input v-model.trim="scopes" maxlength="2048" required placeholder="proxy:llm:chat"></label>
    <label v-if="editing">{{t('enabled')}}<select v-model="enabled"><option :value="true">{{t('true')}}</option><option :value="false">{{t('false')}}</option></select></label>
   </div>
   <button :disabled="busy" class="primary">{{t(editing?'updateGroup':'createGroup')}}</button>
   <button type="button" v-if="editing" @click="reset()">{{t('cancelGroup')}}</button>
  </form>
  <div class="table" v-if="groups.length"><table>
   <thead><tr><th v-for="key in ['name','scopes','enabled','members','revision']" :key="key">{{t(key)}}</th><th></th></tr></thead>
   <tbody><tr v-for="g in groups" :key="g.id">
    <td>{{g.name}}</td><td>{{g.scopes}}</td><td>{{t(String(g.enabled))}}</td><td>{{g.members}}</td><td>{{g.revision}}</td>
    <td><button v-if="g.directory_group_id" @click="reconcile(g)" :disabled="busy">{{t('membershipCheck')}}</button>
    <button @click="role=g" :disabled="busy">{{t(g.pending_review?'rcPending':'rcTitle')}}</button>
    <button @click="reset(g)" :disabled="busy">{{t('editRoute')}}</button></td>
   </tr></tbody>
  </table></div>
  <RoleConditions v-if="role" :key="role.id" :api="api" :role="role" :base="base" @close="role=undefined" @saved="load"/>
  <div v-if="report" class="table">
   <h3>{{report.group.name}} · {{report.group.directory_group_id}}</h3>
   <p>{{t('membershipHint')}}</p>
   <p v-if="!report.rows.length">{{t('empty')}}</p>
   <table v-else>
    <thead><tr><th>{{t('agent_id')}}</th><th>{{t('owner_id')}}</th><th>{{t('membershipCheck')}}</th></tr></thead>
    <tbody><tr v-for="row in report.rows" :key="row.agent_id">
     <td>{{row.agent_id}}</td><td>{{row.owner_id||'—'}}</td><td>{{t('member_'+row.membership)}}</td>
    </tr></tbody>
   </table>
  </div>
  <form v-if="groups.length" @submit.prevent="submit(true)">
   <div class="fields">
    <label>{{t('bindings')}}<select v-model="agent" required>
      <option disabled value="">—</option>
      <option v-for="b in bindings" :value="b.agent_id" :key="b.agent_id">{{b.local_subject}} · {{b.agent_id}} · {{groups.find(g=>g.id===b.group_id)?.name||'—'}}</option>
    </select></label>
    <label>{{t('accessGroups')}}<select v-model="selected" required>
      <option disabled value="">—</option>
      <option v-for="g in groups" :key="g.id" :value="g.id" :disabled="!g.enabled||g.id===binding?.group_id">{{g.name}}</option>
    </select></label>
   </div>
   <p>{{t('groupOverlap')}} {{overlap.join(' ')||'—'}}</p>
   <button :disabled="busy||!overlap.length||selected===binding?.group_id">{{t('assignGroup')}}</button>
  </form>
 </section>
</template>
