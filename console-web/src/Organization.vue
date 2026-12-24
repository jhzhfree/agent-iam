<script setup lang="ts">
import {ref} from 'vue'
import {useI18n} from 'vue-i18n'
type Unit={id:string;parent_id:string|null;external_id:string;display_name:string}
type Preview={move:{id:string;child:string;parent:string|null;proposer:string;expires_at:string};affected_apps:{client_id:string;name:string;direction:number}[];affected_groups:{app_id:string;group_id:string;direction:number}[]}
const props=defineProps<{api:(path:string,method?:string,data?:unknown)=>Promise<any>}>()
const {t}=useI18n()
const base='directory/organization'
const tree=ref<{revision:number;nodes:Unit[]}>(),preview=ref<Preview>()
const child=ref(''),parent=ref(''),ticket=ref(''),notice=ref(''),busy=ref(false)
function label(id:string|null){
  if(!id)return t('orgRoot')
  const n=tree.value?.nodes.find(n=>n.id===id)
  return n?n.display_name+' · '+n.external_id:id
}
async function run(action:'load'|'submit'|'lookup'|'approve'|'reject'){
  if(busy.value)return
  const id=preview.value?.move.id
  if((action==='approve'||action==='reject')&&(!id||!confirm(t('org_'+action)+' '+id)))return
  busy.value=true
  notice.value=''
  preview.value=undefined
  try{
    if(action==='submit'){
      const result=await props.api(base+'/moves','POST',{child:child.value,parent:parent.value||null,
        detach:!parent.value,revision:tree.value!.revision})
      ticket.value=result.id
      notice.value=t('orgSent')
    }else if(action==='approve'||action==='reject'){
      await props.api(base+'/moves/'+id+'/review','POST',{approve:action==='approve'})
      notice.value=t('success')
      tree.value=undefined
      ticket.value=''
    }else if(action==='lookup'){
      if(!/^[0-9a-f-]{36}$/i.test(ticket.value))throw Error()
      preview.value=await props.api(base+'/moves/'+ticket.value)
    }else{
      tree.value=await props.api(base)
      child.value=parent.value=''
    }
  }catch{notice.value=t('orgError')}
  finally{busy.value=false}
}
</script>
<template>
 <section>
  <h2>{{t('orgTitle')}}</h2>
  <p>{{t('orgHelp')}}</p>
  <button :disabled="busy" @click="run('load')">{{t('refresh')}}</button>
  <p role="status">{{notice}}</p>
  <template v-if="tree">
   <form @submit.prevent="run('submit')">
    <label>{{t('orgUnit')}}<select v-model="child" required :disabled="busy">
     <option disabled value="">—</option>
     <option v-for="n in tree.nodes" :key="n.id" :value="n.id">{{label(n.id)}} → {{label(n.parent_id)}}</option>
    </select></label>
    <label>{{t('orgParent')}}<select v-model="parent" :disabled="busy">
     <option value="">{{t('orgRoot')}}</option>
     <option v-for="n in tree.nodes" :key="n.id" :disabled="child===n.id" :value="n.id">{{label(n.id)}}</option>
    </select></label>
    <button :disabled="busy||!child||child===parent">{{t('orgSubmit')}}</button>
   </form>
   <form @submit.prevent="run('lookup')">
    <label>{{t('orgTicket')}}<input v-model.trim="ticket" required :disabled="busy" @input="preview=undefined"></label>
    <button :disabled="busy">{{t('orgLookup')}}</button>
   </form>
   <div v-if="preview">
    <p>{{label(preview.move.child)}} → {{label(preview.move.parent)}}</p>
    <p>{{t('orgBy')}} {{preview.move.proposer}} · {{preview.move.expires_at}}</p>
    <p v-if="!preview.affected_groups.length&&!preview.affected_apps.length">{{t('empty')}}</p>
    <p v-for="a in preview.affected_apps" :key="a.client_id">{{a.direction>0?'+':'−'}} {{t('staffApps')}} · {{a.name}} / {{a.client_id}}</p>
    <p v-for="g in preview.affected_groups" :key="g.app_id+g.group_id">{{g.direction>0?'+':'−'}} {{g.app_id}} / {{g.group_id}}</p>
    <button :disabled="busy" @click="run('approve')">{{t('org_approve')}}</button>
    <button :disabled="busy" @click="run('reject')">{{t('org_reject')}}</button>
   </div>
  </template>
 </section>
</template>
