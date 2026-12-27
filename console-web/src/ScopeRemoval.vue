<script setup lang="ts">
import {computed,ref} from 'vue'
import {useI18n} from 'vue-i18n'
type Member={agent_id:string,agent:string,scopes:string,stamp:string,enabled:boolean}
type Review={stamp:string,id:string,agent_id:string,scope:string,ticket:string,requester:string,state:string,mine:boolean,unchanged:boolean,declared:boolean,expires_at:string}
const props=defineProps<{api:(path:string,method?:string,data?:unknown)=>Promise<any>,app:string,members:Member[],rules:{first_scope:string,second_scope:string}[]}>()
const emit=defineEmits<{refresh:[]}>()
const {t,locale}=useI18n()
const path='certification/'+props.app+'/scope-reviews'
const busy=ref(false),error=ref(false),rows=ref<Review[]>([]),ticket=ref(''),pick=ref('')
const scopes=(m:Member)=>m.scopes.split(' ').filter(Boolean)
const choices=computed(()=>props.members.filter(m=>m.enabled&&scopes(m).length>1).flatMap(m=>scopes(m)
 .filter(s=>/^proxy:(api|mcp):/.test(s)&&!props.rules.some(r=>[r.first_scope,r.second_scope].includes(s)))
 .map(scope=>({m,scope,key:m.agent_id+' '+scope}))))
const selected=computed(()=>choices.value.find(x=>x.key===pick.value))
const keep=(m:Member,scope:string)=>scopes(m).filter(s=>s!==scope).join(' · ')
const member=(r:Review)=>props.members.find(m=>m.agent_id===r.agent_id)
async function run(action='LIST',row?:Review){
 if(busy.value)return
 const x=selected.value
 if(action==='REQUEST'&&(!x||!/^[a-zA-Z0-9_.:-]{1,128}$/.test(ticket.value)))return
 if(action!=='LIST'&&!confirm(t('sr'+action)+' · '+(row?.ticket||ticket.value)+'\n'+(row?.agent_id||x?.m.agent_id)+'\n'+(row?.scope||x?.scope)))return
 busy.value=true;error.value=false
 try{
  if(action==='REQUEST'&&x){
   await props.api(path,'POST',{agent:x.m.agent_id,stamp:x.m.stamp,scope:x.scope,ticket:ticket.value})
   ticket.value='';pick.value=''
  }else if(row){
   await props.api(path+'/'+row.id,'POST',{action})
   if(action==='APPROVE'){emit('refresh');return}
  }
  rows.value=await props.api(path)
 }catch{rows.value=[];error.value=true}
 finally{busy.value=false}
}
function toggle(e:Event){if((e.target as HTMLDetailsElement).open)void run()}
</script>
<template>
<details class="removal" @toggle="toggle">
 <summary>{{t('srTitle')}}</summary>
 <p>{{t('srHint')}}</p>
 <div class="inputs">
  <select :aria-label="t('srSelect')" v-model="pick" :disabled="busy">
   <option value="">{{t('srSelect')}}</option>
   <option v-for="x in choices" :key="x.key" :value="x.key">{{x.m.agent}} · {{x.scope}} · {{x.m.agent_id}}</option>
  </select>
  <input v-model.trim="ticket" maxlength="128" :disabled="busy" :placeholder="t('srTicket')" :aria-label="t('srTicket')">
  <button :disabled="busy||!selected||!/^[a-zA-Z0-9_.:-]{1,128}$/.test(ticket)" @click="run('REQUEST')">{{t('srREQUEST')}}</button>
  <button :disabled="busy" @click="run()">{{t('srReload')}}</button>
 </div>
 <p v-if="selected">{{t('srKeep')}} · {{keep(selected.m,selected.scope)}}</p>
 <p role="alert" v-if="error">{{t('srError')}}</p>
 <div v-for="r in rows" :key="r.id" class="decision">
  <b>{{member(r)?.agent}} · {{r.scope}}</b> · {{r.ticket}} · {{t('sr'+r.state)}}
  <small>{{r.agent_id}} · {{t('rv_requester')}} {{r.requester}}</small>
  <template v-if="r.state==='PENDING'">
   <small>{{t('srUntil')}} {{new Date(r.expires_at).toLocaleString(locale)}}</small>
   <p v-if="!r.unchanged||r.stamp!==member(r)?.stamp">{{t('srDrift')}}</p>
   <p v-else-if="member(r)">{{t('srKeep')}} · {{keep(member(r)!,r.scope)}}</p>
   <button v-if="r.mine" :disabled="busy" @click="run('CANCEL',r)">{{t('srCANCEL')}}</button>
   <template v-else>
    <button :disabled="busy||!r.unchanged||!r.declared||r.stamp!==member(r)?.stamp" @click="run('APPROVE',r)">{{t('srAPPROVE')}}</button>
    <button :disabled="busy" @click="run('REJECT',r)">{{t('srREJECT')}}</button>
   </template>
  </template>
  <p v-if="r.state==='REMOVED'">{{t(r.declared?'srRestored':'srVerified')}}</p>
 </div>
</details>
</template>
<style scoped>
.removal{padding:18px;background:#eff5fc;border:1px solid #d5e4ef;border-radius:14px;overflow-wrap:anywhere;margin:14px 0}
summary{font-weight:650;color:#144e65;cursor:pointer}
.inputs{display:flex;gap:10px;flex-wrap:wrap}.inputs select{flex:2;min-width:0;max-width:100%}.inputs input{flex:1;min-width:135px}
.decision{background:white;margin-top:12px;padding:16px;border-radius:10px}
small{display:block;color:#536478;margin:6px 0}button{margin-right:6px}
</style>
